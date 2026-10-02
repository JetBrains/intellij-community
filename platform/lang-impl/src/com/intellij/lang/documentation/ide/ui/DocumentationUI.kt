// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DEPRECATION")

package com.intellij.lang.documentation.ide.ui

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.documentation.DocumentationContentLayout
import com.intellij.codeInsight.documentation.DocumentationHintEditorPane
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.DEFINITION_TOGGLE_CLASS
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.lookupDocPopupWidth
import com.intellij.codeInsight.documentation.DocumentationLinkHandler
import com.intellij.codeInsight.documentation.DocumentationManager.SELECTED_QUICK_DOC_TEXT
import com.intellij.codeInsight.documentation.DocumentationManager.decorate
import com.intellij.codeInsight.documentation.DocumentationScrollPane
import com.intellij.codeInsight.hint.DefinitionSwitcher
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.ide.DataManager
import com.intellij.lang.LangBundle
import com.intellij.lang.documentation.DocumentationImageResolver
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_BOTTOM
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_CONTENT
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_DEFINITION
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_TOP
import com.intellij.lang.documentation.ide.actions.PRIMARY_GROUP_ID
import com.intellij.lang.documentation.ide.actions.registerBackForwardActions
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.impl.DocumentationPage
import com.intellij.lang.documentation.ide.impl.DocumentationPageContent
import com.intellij.lang.documentation.ide.ui.PopupUpdateEvent.ContentUpdateKind
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.FontSize
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.backend.documentation.impl.DocumentationRequest
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.platform.ide.documentation.DOCUMENTATION_BROWSER
import com.intellij.platform.util.coroutines.flow.collectLatestUndispatched
import com.intellij.ui.ComponentUtil
import com.intellij.ui.PopupHandler
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.EDT
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.SwingTextTrimmer
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.ScreenReader
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.annotations.Nls
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import javax.swing.text.Utilities

internal class DocumentationUI(
  val project: Project,
  val browser: DocumentationBrowser,
  private var isPopup: Boolean = false,
) : DataProvider, Disposable {

  val scrollPane: JScrollPane
  val editorPane: DocumentationHintEditorPane
  val locationLabel: JLabel
  val fontSize: DocumentationFontSizeModel = DocumentationFontSizeModel()
  val switcherToolbarComponent: JComponent
  var useToolwindowBackground: Boolean = false
    set(value) {
      field = value

      editorPane.isOpaque = !value
      if (value) {
        setBackground(JBUI.CurrentTheme.ToolWindow.background())
      }
      else {
        setFromDocumentationBackground(editorPane.backgroundFlow.value)
      }
    }

  private var imageResolver: DocumentationImageResolver? = null
  private val linkHandler: DocumentationLinkHandler
  private val cs = CoroutineScope(Dispatchers.EDT)
  private val myContentUpdates = MutableSharedFlow<ContentUpdateKind>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val contentUpdates: SharedFlow<ContentUpdateKind> = myContentUpdates.asSharedFlow()
  private val myContentSizeUpdates = MutableSharedFlow<PopupUpdateEvent>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val contentSizeUpdates: SharedFlow<PopupUpdateEvent> = myContentSizeUpdates.asSharedFlow()
  private val switcher: DefinitionSwitcher<DocumentationRequest>
  val fontSizeWheelListener: FontSizeMouseWheelListener = FontSizeMouseWheelListener(fontSize)
  var popupModel: DocumentationPopupModel? = null
    set(value) {
      field = value

      if (value == null) {
        (scrollPane as DocumentationScrollPane).setViewportView(editorPane, locationLabel)
        if (!useToolwindowBackground) {
          setFromDocumentationBackground(editorPane.backgroundFlow.value)
        }
      }

      displayedContent?.let { content ->
        showContent(content.copy(replacesDefinitionToggle = value != null))
      }
      updatePopupPages()
      updatePopupLocation()
    }
  private var contentKind: ContentKind? = null
  private var displayedContent: DisplayedContent? = null
  private var initialDecoratedData: PreviousDecoratedStyle? = null
  private var packedWidth: Int = -1
  private val packedHeights = HashMap<Int, Int>()

  /**
   * When `true`, [DocumentationPageContent.Empty] skips all UI updates (text, scroll, images)
   * and only emits [ContentUpdateKind.NoDocumentation] to the flow, so the popup can hide reactively.
   */
  var skipEmptyContent: Boolean = false

  private val customStyleFlow: MutableStateFlow<CustomStyle?> = MutableStateFlow(null)

  init {
    scrollPane = DocumentationScrollPane()
    editorPane = DocumentationHintEditorPane(
      project,
      DocumentationScrollPane.keyboardActions { ComponentUtil.getParentOfType(JScrollPane::class.java, editorPane) },
    ) {
      imageResolver?.resolveImage(it)
    }
    editorPane.setInPopup(isPopup)
    Disposer.register(this, editorPane)
    scrollPane.addMouseWheelListener(fontSizeWheelListener)
    linkHandler = DocumentationLinkHandler.createAndRegister(editorPane, this, ::linkActivated)
    editorPane.installBackLinkHover()
    switcher = createSwitcher()
    switcherToolbarComponent = switcher.createToolbar().component.apply {
      border = JBUI.Borders.empty(DocumentationHtmlUtil.spaceBeforeParagraph,
                                  DocumentationHtmlUtil.contentOuterPadding - 4,
                                  0,
                                  DocumentationHtmlUtil.contentOuterPadding - 4)
    }
    val textTrimmer = SwingTextTrimmer.createCenterTrimmer(0.8f)
    locationLabel = object : JLabel() {
      override fun getToolTipText(): String? =
        if (textTrimmer.isTrimmed) text else null
    }.apply {
      iconTextGap = 6
      border = JBUI.Borders.empty(
        DocumentationHtmlUtil.spaceBeforeParagraph,
        LineTooltipRenderer.CONTENT_PADDING,
        2 + DocumentationHtmlUtil.contentOuterPadding, DocumentationHtmlUtil.contentOuterPadding)
      putClientProperty(SwingTextTrimmer.KEY, textTrimmer)
    }
    scrollPane.setViewportView(editorPane, locationLabel)
    trackDocumentationBackgroundChange(this) {
      if (!useToolwindowBackground) {
        setFromDocumentationBackground(it)
      }
    }

    browser.ui = this
    Disposer.register(this, browser)

    for (action in linkHandler.createLinkActions()) {
      action.registerCustomShortcutSet(editorPane, this)
    }
    registerBackForwardActions(editorPane)

    val contextMenu = PopupHandler.installPopupMenu(
      editorPane,
      PRIMARY_GROUP_ID,
      "documentation.pane.content.menu"
    )
    Disposer.register(this) { editorPane.removeMouseListener(contextMenu) }

    DataManager.registerDataProvider(editorPane, this)

    fetchingMessage()
    cs.launch(CoroutineName("DocumentationUI content update"), start = CoroutineStart.UNDISPATCHED) {
      browser.pageFlow.collectLatestUndispatched { page ->
        handlePage(page)
      }
    }
    cs.launch(CoroutineName("DocumentationUI font size update"), start = CoroutineStart.UNDISPATCHED) {
      fontSize.updates.collect {
        editorPane.applyFontProps(it)
        resetPackedSizes()
        myContentSizeUpdates.emit(PopupUpdateEvent.FontChanged)
      }
    }
    cs.launch(CoroutineName("DocumentationUI content size update emission"), start = CoroutineStart.UNDISPATCHED) {
      myContentUpdates.collect {
        myContentSizeUpdates.emit(PopupUpdateEvent.ContentChanged(it))
      }
    }
  }

  fun setBackground(color: Color) {
    if (popupModel != null) return
    editorPane.parent.background = color
    scrollPane.viewport.background = color
    switcherToolbarComponent.background = color
  }

  private fun setFromDocumentationBackground(color: Color) {
    // Force update of the background color for scroll pane
    @Suppress("UseJBColor")
    setBackground(Color(color.rgb))
  }

  override fun dispose() {
    cs.cancel("DocumentationUI disposal")
    clearImages()
  }

  override fun getData(dataId: String): Any? {
    return when {
      DOCUMENTATION_BROWSER.`is`(dataId) -> browser
      SELECTED_QUICK_DOC_TEXT.`is`(dataId) -> editorPane.selectedText?.replace(160.toChar(), ' ') // IDEA-86633
      else -> null
    }
  }

  fun setTemporaryEditorBackground(color: Color): Disposable {
    val editorBG = editorPane.background
    editorPane.background = color
    return Disposable {
      editorPane.background = editorBG
    }
  }

  fun trackDocumentationBackgroundChange(disposable: Disposable, onChange: (Color) -> Unit) {
    val job = cs.launch {
      editorPane.backgroundFlow.collectLatest {
        withContext(Dispatchers.EDT) {
          onChange(it)
        }
      }
    }
    Disposer.register(disposable) {
      job.cancel()
    }
  }

  /**
   * Tracks changes to a custom style and invokes the provided callback when the style changes.
   *
   * @param disposable A disposable object to manage the lifecycle of style change tracking. The tracking will stop when this disposable is disposed.
   * @param onChange A callback function that is invoked whenever the custom style changes. The function receives the updated `CustomStyle` or `null` if no style is available.
   */
  fun trackDocumentationCustomStyleChange(disposable: Disposable, onChange: (CustomStyle?) -> Unit) {
    val job = cs.launch {
      customStyleFlow.collectLatest {
        withContext(Dispatchers.EDT) {
          onChange(it)
        }
      }
    }
    Disposer.register(disposable) {
      job.cancel()
    }
  }

  private fun clearImages() {
    imageResolver = null
  }

  fun reloadAsDetached() {
    val localInitialDecoratedData = initialDecoratedData
    if (localInitialDecoratedData != null && editorPane.isCustomSettingsEnabled) {
      editorPane.isCustomSettingsEnabled = false
      editorPane.background = localInitialDecoratedData.backgroundColor
      editorPane.applyFontProps(localInitialDecoratedData.fontSize)
    }
    isPopup = false
    displayedContent?.let { content ->
      showContent(content.copy(showsBackLink = false, replacesDefinitionToggle = false))
    }
    locationLabel.isVisible = !locationLabel.text.isNullOrEmpty()
    editorPane.setInPopup(false)
    updateSwitcherVisibility()
  }

  private val outerPadding: Int
    get() = if (isPopup) PopupLayoutConstraints.DOCUMENTATION_PADDING else DocumentationHtmlUtil.contentOuterPadding

  private suspend fun handlePage(page: DocumentationPage) {
    val presentation = page.request.presentation
    switcher.elements = page.requests.toTypedArray()
    switcher.index = page.requests.indexOf(page.request)
    updatePopupPages()
    if (!editorPane.isCustomSettingsEnabled) {
      updateSwitcherVisibility()
    }
    page.contentFlow.collectLatestUndispatched {
      handleContent(presentation, it)
    }
  }

  fun selectPage(index: Int) {
    if (index !in switcher.elements.indices) return

    switcher.index = index
    browser.selectRequest(switcher.getCurrentElement())
  }

  fun editorPanePreferredWidth(): Int {
    val width = packedWidth
    if (width >= 0) return width

    return editorPane.getPackedWidth(editorPane.contentLayout.popupMinWidth(), JBUIScale.scale(DocumentationHtmlUtil.docPopupMaxWidth))
      .also { packedWidth = it }
  }

  fun editorPanePreferredHeight(width: Int): Int = packedHeights.getOrPut(width) { editorPane.getPackedSize(width, width).height }

  private fun resetPackedSizes() {
    packedWidth = -1
    packedHeights.clear()
  }

  private fun updatePopupLocation() {
    resetPackedSizes()

    val model = popupModel ?: return

    model.locationText = locationLabel.text
    model.locationIcon = locationLabel.icon
    model.locationVisible = locationLabel.isVisible
    model.bottomPadding = editorPane.contentLayout.bottomPadding()
    model.definitionToggle = displayedContent?.definitionDetailsExpanded?.let { expanded ->
      DefinitionToggle(
        text = LangBundle.message(if (expanded) "show.less" else "show.more"),
        icon = DocumentationHtmlUtil.getDefinitionToggleIcon(expanded),
        expanded = expanded,
      )
    }
    model.contentRevision++
    model.invalidateOverlayPlacement()
  }

  private fun showContent(content: DisplayedContent) {
    if (content == displayedContent) return

    displayedContent = content
    val restore = uiSnapshot()
    editorPane.text = content.html()
    restore()
  }

  private fun updatePopupPages() {
    val model = popupModel ?: return

    model.pageCount = switcher.elements.size
    model.pageIndex = switcher.index.coerceIn(0, (switcher.elements.size - 1).coerceAtLeast(0))
  }

  fun updateSwitcherVisibility(forceTopMarginDisabled: Boolean = false) {
    val visible = switcher.elements.count() > 1
    switcherToolbarComponent.isVisible = visible
    val topPadding = if (isPopup) outerPadding else outerPadding - DocumentationHtmlUtil.spaceBeforeParagraph
    editorPane.border =
      if (forceTopMarginDisabled) JBUI.Borders.emptyTop(topPadding)
      else JBUI.Borders.emptyTop(
        if (visible) 0 else topPadding
      )
  }

  private suspend fun handleContent(presentation: TargetPresentation, pageContent: DocumentationPageContent?) {
    when (pageContent) {
      null -> {
        // to avoid flickering: don't show ""Fetching..." message right away, give a chance for documentation to load
        delay(DEFAULT_UI_RESPONSE_TIMEOUT) // this call will be immediately cancelled once a new emission happens
        clearImages()
        fetchingMessage()
        applyUIState(UIState.Reset)
      }
      DocumentationPageContent.Empty -> {
        if (skipEmptyContent) {
          // Don't touch UI at all — no clearImages, no text update, no scrollRectToVisible.
          // Any of these can trigger Swing repaint that re-shows the hidden popup window.
          // Just emit to the flow so the popup can react.
          contentKind = ContentKind.NoDocumentation
          check(myContentUpdates.tryEmit(ContentUpdateKind.NoDocumentation))
          return
        }
        clearImages()
        noDocumentationMessage()
        applyUIState(UIState.Reset)
      }
      is DocumentationPageContent.Content -> {
        clearImages()
        handleContent(presentation, pageContent)
      }
    }
  }

  private suspend fun handleContent(presentation: TargetPresentation, pageContent: DocumentationPageContent.Content) {
    val content = pageContent.content
    imageResolver = content.imageResolver
    val linkChunk = linkChunk(presentation.presentableText, pageContent.links)
    val decoratedData = extractAdditionalData(content.html)
    val decorated = decorate(decoratedData?.html ?: content.html, null, linkChunk)
    if (!updateContent(decorated, presentation, ContentKind.DocumentationPage, decoratedData?.decoratedStyle, pageContent.definitionToggled)) {
      return
    }
    val uiState = pageContent.uiState
    if (uiState != null) {
      yield()
      applyUIState(uiState)
    }
  }


  internal data class CustomStyle(val backgroundColor: Color?, val customEnabled: Boolean)

  private data class DecoratedData(@NlsSafe val html: String, val decoratedStyle: DecoratedStyle?)
  private data class DecoratedStyle(val fontSize: Float?, val backgroundColor: Color?, val customEnabled: Boolean)
  private data class PreviousDecoratedStyle(val fontSize: FontSize, val backgroundColor: Color)

  private fun extractAdditionalData(@NlsSafe html: String): DecoratedData? {
    if (!html.startsWith("<" + DocumentationHtmlUtil.codePreviewFloatingKey)) return null
    val document: Document = Jsoup.parse(html)
    val children = document.getElementsByTag(DocumentationHtmlUtil.codePreviewFloatingKey)
    if (children.size != 1) return null
    val element = children[0]
    val plain = element.attribute("plain")?.value?.toBoolean()
    if (plain == true) {
      return DecoratedData(element.html(), DecoratedStyle(null, null, true))
    }
    if (!isPopup) {
      return DecoratedData("<div style=\"min-width: 150px; max-width: 300px; padding: 0; margin: 0;\"> " +
                           element.children()[0].html() + "</div></div>", null)
    }
    val backgroundColor = element.attribute("background-color")?.value ?: return null
    val fontSize = element.attribute("font-size")?.value?.toFloat() ?: return null
    if (element.children().size != 1) return null
    return DecoratedData(element.children()[0].html(), DecoratedStyle(fontSize, Color.decode(backgroundColor), true))
  }

  private fun fetchingMessage() {
    updateContent(message(CodeInsightBundle.message("javadoc.fetching.progress")), null, ContentKind.InfoMessage)
  }

  private fun noDocumentationMessage() {
    updateContent(message(CodeInsightBundle.message("no.documentation.found")), null, ContentKind.NoDocumentation)
  }

  private fun message(message: @Nls String): @Nls String {
    return HtmlChunk.div()
      .setClass(CLASS_CONTENT)
      .children(HtmlChunk.p().addText(message))
      .wrapWith("body")
      .wrapWith("html")
      .toString()
  }

  private fun updateContent(
    text: @Nls String,
    presentation: TargetPresentation?,
    newContentKind: ContentKind,
    decoratedStyle: DecoratedStyle? = null,
    definitionToggled: Boolean = false,
  ): Boolean {
    EDT.assertIsEdt()
    val content = DisplayedContent(
      text,
      showsBackLink = isPopup && newContentKind == ContentKind.DocumentationPage && browser.history.canBackward(),
      replacesDefinitionToggle = popupModel != null,
    )
    if (displayedContent == content &&
        locationLabel.text == presentation?.locationText &&
        locationLabel.icon == presentation?.locationIcon &&
        contentKind == newContentKind) {
      return false
    }
    val oldContentKind = contentKind
    contentKind = newContentKind
    displayedContent = content
    val blocks = content.blocks
    val lastBlock = blocks.lastOrNull()
    editorPane.contentLayout = DocumentationContentLayout(
      codeOnly = isPopup && newContentKind == ContentKind.DocumentationPage && blocks.isNotEmpty() && blocks.all {
        it.hasClass(CLASS_DEFINITION) || it.hasClass(CLASS_BOTTOM) || it.hasClass(CLASS_TOP)
      },
      endsWithDefinitionToggle = lastBlock != null &&
                                 lastBlock.hasClass(CLASS_DEFINITION) &&
                                 lastBlock.children().lastOrNull()?.hasClass(DEFINITION_TOGGLE_CLASS) == true,
    )
    editorPane.text = content.html()
    customizePane(decoratedStyle)
    if (presentation?.locationText != null) {
      locationLabel.text = presentation.locationText
      locationLabel.toolTipText = presentation.locationText
      locationLabel.icon = presentation.locationIcon
      locationLabel.isVisible = true
    }
    else {
      locationLabel.text = ""
      locationLabel.icon = null
      locationLabel.toolTipText = null
      locationLabel.isVisible = isPopup && decoratedStyle?.customEnabled != true && !editorPane.contentLayout.toolbarFitsToggleRow()
    }
    updatePopupLocation()
    check(myContentUpdates.tryEmit(
      when (newContentKind) {
        ContentKind.InfoMessage -> ContentUpdateKind.InfoMessage
        ContentKind.NoDocumentation -> ContentUpdateKind.NoDocumentation
        ContentKind.DocumentationPage -> when {
          definitionToggled -> ContentUpdateKind.DefinitionToggled
          oldContentKind != newContentKind -> ContentUpdateKind.DocumentationPageOpened
          else -> ContentUpdateKind.DocumentationPageNavigated
        }
      }))
    return true
  }

  private fun customizePane(decoratedStyle: DecoratedStyle?) {
    if (decoratedStyle != null && decoratedStyle.backgroundColor != null) {
      updateSwitcherVisibility(true)
    }
    else {
      updateSwitcherVisibility()
    }
    customStyleFlow.value = CustomStyle(decoratedStyle?.backgroundColor, decoratedStyle?.customEnabled == true)

    if (decoratedStyle?.customEnabled == true && isPopup) {
      editorPane.setForcedMinWidth(JBUIScale.scale(lookupDocPopupWidth))
    }
    else {
      editorPane.setForcedMinWidth(0)
    }

    if (isPopup && (decoratedStyle != null &&
                    decoratedStyle.backgroundColor != editorPane.background ||
                    decoratedStyle == null && initialDecoratedData != null &&
                    initialDecoratedData?.backgroundColor != editorPane.background)) {
      if (initialDecoratedData == null) {
        initialDecoratedData = PreviousDecoratedStyle(fontSize.value, editorPane.background)
      }

      if (decoratedStyle != null && decoratedStyle.backgroundColor != null) {
        editorPane.isCustomSettingsEnabled = true
        val decoratedFontSize = decoratedStyle.fontSize
        if (decoratedFontSize != null) {
          editorPane.setFont(UIUtil.getFontWithFallback(editorPane.getFontName(), Font.PLAIN, JBUIScale.scale(decoratedFontSize).toInt()))
        }
        editorPane.background = decoratedStyle.backgroundColor
      }
      else {
        val localInitialDecoratedData = initialDecoratedData
        if (localInitialDecoratedData != null) {
          editorPane.isCustomSettingsEnabled = false
          editorPane.background = localInitialDecoratedData.backgroundColor
          editorPane.applyFontProps(localInitialDecoratedData.fontSize)
        }
      }
    }
  }

  private fun applyUIState(uiState: UIState) {
    when (uiState) {
      UIState.Reset -> {
        editorPane.scrollRectToVisible(Rectangle(0, 0))
        if (ScreenReader.isActive()) {
          editorPane.caretPosition = 0
        }
      }
      is UIState.ScrollToAnchor -> {
        UIUtil.scrollToReference(editorPane, uiState.anchor)
      }
      is UIState.RestoreFromSnapshot -> {
        uiState.snapshot.invoke()
      }
    }
  }

  private fun linkActivated(href: String) {
    if (href == DisplayedContent.BACK_LINK) {
      if (browser.history.canBackward()) browser.history.backward()
    }
    else if (href.startsWith("#")) {
      UIUtil.scrollToReference(editorPane, href.removePrefix("#"))
    }
    else {
      browser.handleLink(href)
    }
  }

  fun getLastDefinitionToggleCenterY(target: Component): Int? {
    if (!editorPane.contentLayout.toolbarFitsToggleRow() || locationLabel.isVisible) return null
    val bounds = getDefinitionToggleBounds() ?: return null
    return SwingUtilities.convertPoint(editorPane, 0, bounds.centerY.toInt(), target).y
  }

  fun getDefinitionToggleBounds(): Rectangle? {
    val offset = definitionToggleOffset() ?: return null
    return editorPane.modelToView2D(offset)?.bounds
  }

  fun getDefinitionFadeBounds(): Rectangle? {
    if (displayedContent?.definitionDetailsExpanded != false) return null

    val lastRowEnd = (definitionToggleOffset() ?: return null) - 1
    val rowStart = Utilities.getRowStart(editorPane, lastRowEnd).takeIf { it >= 0 } ?: return null
    val row = editorPane.modelToView2D(lastRowEnd) ?: return null
    val start = editorPane.modelToView2D(rowStart) ?: return null

    val x = start.x.toInt()
    return Rectangle(x, row.y.toInt(), editorPane.width - 2 * x, row.height.toInt())
  }

  fun toggleDefinition() {
    linkActivated(TOGGLE_EXPANDABLE_DEFINITION)
  }

  private fun definitionToggleOffset(): Int? = DocumentationHtmlUtil.findLink(editorPane.document, TOGGLE_EXPANDABLE_DEFINITION)?.startOffset

  fun uiSnapshot(): UISnapshot {
    EDT.assertIsEdt()
    val viewRect = editorPane.visibleRect
    val highlightedLink = linkHandler.highlightedLink
    return {
      EDT.assertIsEdt()
      linkHandler.highlightLink(highlightedLink)
      editorPane.scrollRectToVisible(viewRect)
      if (ScreenReader.isActive()) {
        editorPane.caretPosition = 0
      }
    }
  }

  private fun createSwitcher(): DefinitionSwitcher<DocumentationRequest> {
    val requests = browser.page.requests
    return DefinitionSwitcher(requests.toTypedArray(), scrollPane) {
      browser.selectRequest(it)
    }
  }

  private enum class ContentKind {
    InfoMessage,
    NoDocumentation,
    DocumentationPage,
  }
}
