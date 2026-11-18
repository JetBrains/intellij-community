// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.ui.preview

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolder
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.application
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.PreviewCommandRunnability
import org.intellij.plugins.markdown.settings.MarkdownExtensionsSettings
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.intellij.plugins.markdown.util.MarkdownPluginScope
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseEvent
import java.beans.PropertyChangeListener
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent
import javax.swing.JPanel


@Internal
class MarkdownPreviewFileEditor(
  private val project: Project,
  private val file: VirtualFile,
  private val document: Document,
) : UserDataHolder by UserDataHolderBase(), FileEditor {
  private val htmlPanelWrapper: JPanel = JPanel(BorderLayout()).apply { addComponentListener(AttachPanelOnVisibilityChangeListener()) }
  private var panel: MarkdownHtmlPanel? = null
  var lastPanelProviderInfo: MarkdownHtmlPanelProvider.ProviderInfo? = null
    private set

  private var lastRenderedContent = ""

  private var mainEditor = MutableStateFlow<Editor?>(null)

  private var isDisposed: Boolean = false

  private val coroutineScope = MarkdownPluginScope.createChildScope(project)

  /**
   * [updateHtml] performs heavy calculations,
   * this field is responsible for debouncing: only one calculation is allowed simultaneously
   */
  private val updateHtmlInProgress = AtomicReference<Job>()

  init {
    coroutineScope.launch {
      mainEditor.filterNotNull().first()
      prepareAndAttachHtmlPanel()
    }

    val messageBusConnection = application.messageBus.connect(this)
    val settingsChangedListener = UpdatePanelOnSettingsChangedListener()
    messageBusConnection.subscribe(MarkdownSettings.ChangeListener.TOPIC, settingsChangedListener)
    messageBusConnection.subscribe(
      MarkdownExtensionsSettings.ChangeListener.TOPIC,
      MarkdownExtensionsSettings.ChangeListener { fromSettingsDialog: Boolean ->
        if (!fromSettingsDialog) {
          coroutineScope.launch(Dispatchers.EDT) {
            val editor = mainEditor.firstOrNull() ?: return@launch
            val offset = editor.caretModel.offset
            panel?.reloadWithOffset(offset)
          }
        }
      })

    StartupUiUtil.addAwtListener(AWTEvent.MOUSE_EVENT_MASK, this) { event ->
      if (event is MouseEvent && event.id == MouseEvent.MOUSE_CLICKED && event.button == MouseEvent.BUTTON3
          && UIUtil.isDescendingFrom(event.component, htmlPanelWrapper)
          && event.component.isShowing() && htmlPanelWrapper.isShowing()
          && component.containsScreenLocation(event.locationOnScreen)
      ) {
        val context = SimpleDataContext.builder()
          .setParent(DataManager.getInstance().getDataContext(event.component))
          .add(PREVIEW_POPUP_POINT, RelativePoint.fromScreen(event.locationOnScreen))
          .add(PlatformCoreDataKeys.FILE_EDITOR, this@MarkdownPreviewFileEditor)
          .build()
        val group = requireNotNull(ActionUtil.getActionGroup("Markdown.PreviewGroup"))
        val popup = JBPopupFactory.getInstance().createActionGroupPopup(
          null,
          group,
          context,
          JBPopupFactory.ActionSelectionAid.MNEMONICS,
          true
        )
        popup.showInScreenCoordinates(event.component, event.locationOnScreen)
      }
    }
  }

  private fun JComponent.containsScreenLocation(screenLocation: Point): Boolean {
    val relativeX = screenLocation.x - locationOnScreen.x
    val relativeY = screenLocation.y - locationOnScreen.y
    return (relativeX >= 0 && relativeX < size.width && relativeY >= 0 && relativeY < size.height)
  }

  private suspend fun setupScrollHelper() {
    val editor = mainEditor.firstOrNull() ?: return
    val actualEditor = editor as? EditorImpl ?: return
    val scrollPane = actualEditor.scrollPane
    val helper = PreciseVerticalScrollHelper(actualEditor) { (panel as? MarkdownHtmlPanelEx) }
    scrollPane.addMouseWheelListener(helper)
    Disposer.register(this@MarkdownPreviewFileEditor) { scrollPane.removeMouseWheelListener(helper) }
  }

  fun setMainEditor(editor: Editor) {
    check(mainEditor.value == null)
    mainEditor.value = editor
    logger.info("MarkdownPreviewFileEditor: the main editor has been set")
    if (Registry.`is`("markdown.experimental.boundary.precise.scroll.enable")) {
      coroutineScope.launch { setupScrollHelper() }
    }
  }

  fun scrollToLine(editor: Editor, line: Int) {
    coroutineScope.launch(Dispatchers.EDT) {
      panel?.scrollTo(editor, line)
    }
  }

  @RequiresEdt
  fun followEditor(editor: Editor): Boolean {
    val actualPanel = panel as? MarkdownHtmlPanelEx ?: return false
    if (!actualPanel.canScrollToSourceOffset) return false
    val y = editor.scrollingModel.verticalScrollOffset
    val line = editor.yToVisualLine(y)
    val lineTop = editor.visualLineToY(line)
    val lineStart = editor.visualPositionToOffset(VisualPosition(line, 0))
    val nextLineStart = editor.visualPositionToOffset(VisualPosition(line + 1, 0))
    val fraction = ((y - lineTop).toDouble() / editor.lineHeight).coerceIn(0.0, 1.0)
    actualPanel.scrollToSourceOffset(lineStart + fraction * (nextLineStart - lineStart).coerceAtLeast(0))
    return true
  }

  override fun getComponent(): JComponent {
    return htmlPanelWrapper
  }

  override fun getPreferredFocusedComponent(): JComponent? {
    return panel?.component
  }

  override fun getName(): String {
    return MarkdownBundle.message("markdown.editor.preview.name")
  }

  override fun setState(state: FileEditorState) {}

  override fun isModified(): Boolean {
    return false
  }

  override fun isValid(): Boolean {
    return true
  }

  override fun addPropertyChangeListener(listener: PropertyChangeListener) {}

  override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

  override fun getFile(): VirtualFile {
    return file
  }

  override fun dispose() {
    if (panel != null) {
      detachHtmlPanel()
    }
    cancelHtmlUpdate()
    isDisposed = true
    coroutineScope.cancel()
  }

  private fun findAvailablePanelProvider(preferredProvider: MarkdownHtmlPanelProvider): MarkdownHtmlPanelProvider? {
    if (preferredProvider.isAvailable() === MarkdownHtmlPanelProvider.AvailabilityInfo.AVAILABLE) {
      return preferredProvider
    }
    return MarkdownHtmlPanelProvider.getProviders().firstOrNull { it.isAvailable() === MarkdownHtmlPanelProvider.AvailabilityInfo.AVAILABLE }
  }

  private fun retrievePanelProvider(settings: MarkdownSettings): MarkdownHtmlPanelProvider {
    var preferredProvider = MarkdownHtmlPanelProvider.createFromInfo(settings.previewPanelProviderInfo)
    val availableProvider = findAvailablePanelProvider(preferredProvider)
    if (availableProvider == null) {
      val registeredProviders = MarkdownHtmlPanelProvider.getProviders()
      logger.warn("Cannot find any available preview panel provider. Registered providers: ${registeredProviders.joinToString { it.providerInfo.name }}")
    }
    else if (availableProvider !== preferredProvider) {
      logger.warn("Cannot use preview panel provider '${preferredProvider.providerInfo.name}'. Using the first one that is available: ${availableProvider.providerInfo.name}")
      settings.previewPanelProviderInfo = availableProvider.providerInfo
      preferredProvider = availableProvider
    }
    lastPanelProviderInfo = settings.previewPanelProviderInfo
    return preferredProvider
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun updateHtml() {
    cancelHtmlUpdate()
    startHtmlUpdate()
  }

  private suspend fun doUpdateHtml() {
    logger.debug("MarkdownPreviewFileEditor: updateHtml")
    val panel = this.panel ?: run {
      logger.debug("MarkdownPreviewFileEditor: panel is null, cannot update preview")
      return
    }

    if (isDisposed) {
      logger.warn("MarkdownPreviewFileEditor: cannot update preview for disposed file ${file.path}")
      return
    }

    if (!file.isValid) {
      logger.warn("MarkdownPreviewFileEditor: Cannot update preview for invalid file ${file.path}")
      return
    }

    lastRenderedContent = generateContent(panel)
    if (PreviewCommandRunnability.getInstance().resolvePending()) {
      logger.debug("MarkdownPreviewFileEditor: regenerating after resolving preview run commands")
      lastRenderedContent = generateContent(panel)
    }

    val editor = mainEditor.firstOrNull() ?: run {
      logger.warn("MarkdownPreviewFileEditor: editor is null, cannot update preview")
      return
    }

    writeIntentReadAction {
      val offset = editor.caretModel.offset
      val line = editor.document.getLineNumber(offset)
      logger.debug("MarkdownPreviewFileEditor: setContent length: ${lastRenderedContent.length}, offset: $offset, line: $line")
      if (panel is MarkdownContentPanel) {
        panel.setMarkdown(lastRenderedContent, offset, line, file)
      }
      else {
        panel.setHtml(lastRenderedContent, offset, line, file)
      }
      logger.debug("MarkdownPreviewFileEditor: setContent finished")
    }
  }

  private suspend fun generateContent(panel: MarkdownHtmlPanel): String {
    return readAction {
      val text = if (panel is MarkdownContentPanel) {
        document.text
      }
      else {
        val textPreprocessor = retrievePanelProvider(MarkdownSettings.getInstance()).sourceTextPreprocessor
        textPreprocessor.preprocessText(project, document, file)
      }
      logger.debug("MarkdownPreviewFileEditor: readAction finished")
      text
    }
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun detachHtmlPanel() {
    val panel = this.panel
    if (panel != null) {
      htmlPanelWrapper.remove(panel.component)
      Disposer.dispose(panel)
      this.panel = null
    }
    putUserData(PREVIEW_BROWSER, null)
  }

  private suspend fun preparePanelProvider() {
    withContext(Dispatchers.Default) {
      try {
        // createFromInfo fails when no provider is registered.
        if (MarkdownHtmlPanelProvider.getProviders().isNotEmpty()) {
          val preferredProvider = MarkdownHtmlPanelProvider.createFromInfo(MarkdownSettings.getInstance().previewPanelProviderInfo)
          findAvailablePanelProvider(preferredProvider)?.prepare()
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        logger.error("Cannot prepare preview panel provider", e)
      }
    }
  }

  private suspend fun prepareAndAttachHtmlPanel() {
    preparePanelProvider()
    withContext(Dispatchers.EDT) {
      attachHtmlPanel()
    }
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun attachHtmlPanel() {
    ThreadingAssertions.assertEventDispatchThread()

    if (panel != null) {
      logger.debug("MarkdownPreviewFileEditor: the panel is already attached")
      return
    }
    if (!htmlPanelWrapper.isVisible) {
      logger.debug("MarkdownPreviewFileEditor: the preview is hidden")
      return
    }
    if (!MarkdownHtmlPanelProvider.hasAvailableProviders()) {
      logger.debug("MarkdownPreviewFileEditor: no preview panel provider is available")
      return
    }
    logger.info("MarkdownPreviewFileEditor: attachHtmlPanel")
    val settings = MarkdownSettings.getInstance()
    val panelProvider = retrievePanelProvider(settings)
    val panel = panelProvider.createHtmlPanel(project, file)
    this.panel = panel
    document.addDocumentListener(ReparseContentDocumentListener(), panel)
    htmlPanelWrapper.add(panel.component, BorderLayout.CENTER)
    if (htmlPanelWrapper.isShowing) htmlPanelWrapper.validate()
    htmlPanelWrapper.repaint()
    lastRenderedContent = ""
    putUserData(PREVIEW_BROWSER, WeakReference(panel))
    updateHtml()
  }

  private inner class ReparseContentDocumentListener : DocumentListener {
    override fun documentChanged(event: DocumentEvent) {
      updateHtml()
    }
  }

  private fun startHtmlUpdate() {
    val job = coroutineScope.launch(Dispatchers.EDT) {
      doUpdateHtml()
    }
    val set = updateHtmlInProgress.compareAndSet(null, job)
    if (!set) {
      job.cancel()
    }
  }

  private fun cancelHtmlUpdate() {
    updateHtmlInProgress.getAndSet(null)?.cancel()
  }

  private inner class AttachPanelOnVisibilityChangeListener : ComponentAdapter() {
    override fun componentShown(event: ComponentEvent) {
      if (panel == null) {
        coroutineScope.launch { prepareAndAttachHtmlPanel() }
      }
    }

    override fun componentHidden(event: ComponentEvent) {
      if (panel != null) {
        detachHtmlPanel()
      }
    }
  }

  private inner class UpdatePanelOnSettingsChangedListener : MarkdownSettings.ChangeListener {
    override fun beforeSettingsChanged(settings: MarkdownSettings) {}

    override fun settingsChanged(settings: MarkdownSettings) {
      coroutineScope.launch {
        preparePanelProvider()
        withContext(Dispatchers.EDT) {
          if (htmlPanelWrapper.isVisible) {
            if (panel == null) {
              attachHtmlPanel()
            }
            else if (lastPanelProviderInfo == null ||
                     MarkdownHtmlPanelProvider.createFromInfo(lastPanelProviderInfo!!) != retrievePanelProvider(settings)) {
              detachHtmlPanel()
              attachHtmlPanel()
            }
            else {
              panel?.reloadStyles()
              updateHtml()
            }
          }
        }
      }
    }
  }

  companion object {
    private val logger = thisLogger()

    val PREVIEW_BROWSER: Key<WeakReference<MarkdownHtmlPanel>> = Key.create("PREVIEW_BROWSER")

    @Internal
    val PREVIEW_POPUP_POINT: DataKey<RelativePoint> = DataKey.create("PREVIEW_POPUP_POINT")
    @Internal
    val PREVIEW_BROWSER_ACTIONS: DataKey<WeakReference<MarkdownPreviewBrowserActions>> = DataKey.create("PREVIEW_BROWSER_ACTIONS")
  }
}
