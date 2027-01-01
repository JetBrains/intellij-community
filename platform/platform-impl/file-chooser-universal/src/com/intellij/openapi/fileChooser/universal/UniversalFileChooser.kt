// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.universal

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.dnd.DroppedFileCopy
import com.intellij.ide.ui.ProductIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.toolbarLayout.ToolbarLayoutStrategy
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDialog
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileChooser.NioFileChooserDialog
import com.intellij.openapi.fileChooser.PathChooserDialog
import com.intellij.openapi.fileChooser.PathValidationException
import com.intellij.openapi.fileChooser.impl.FileChooserUsageCollector
import com.intellij.openapi.fileChooser.impl.FileChooserUtil
import com.intellij.openapi.fileChooser.universal.UniversalFileChooser.Panel
import com.intellij.openapi.fileChooser.universal.UniversalFileChooser.toVirtualFile
import com.intellij.openapi.fileChooser.universal.UniversalFileChooser.validateChosenFiles
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor.MountStatus
import com.intellij.openapi.observable.util.whenDisposed
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.ui.ComponentValidator
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.ui.getUserData
import com.intellij.openapi.ui.putUserData
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.progress.ProgressState
import com.intellij.platform.util.progress.RawProgressReporter
import com.intellij.platform.util.progress.createProgressPipe
import com.intellij.platform.util.progress.reportRawProgress
import com.intellij.ui.ClientProperty
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.UIBundle
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.tree.ui.DefaultTreeUI
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.Consumer
import com.intellij.util.SystemProperties
import com.intellij.util.ThrowableConsumer
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.containers.toArray
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.GridBagLayout
import java.awt.Toolkit
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.Supplier
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeWillExpandListener
import javax.swing.tree.ExpandVetoException
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name
import kotlin.time.Duration.Companion.seconds

private const val leftPanel: Boolean = false

/**
 * The size of the browser panel when nothing is stored in the dimension service yet.
 * A half of the screen is used only when the screen is too small to fit these values.
 */
private const val defaultWidth: Int = 700
private const val defaultHeight: Int = 500

private val LOG = logger<UniversalFileChooser>()

/**
 * The holder of the toolbar in the tab of a contributor. The holder has no size while the toolbar has nothing to show.
 *
 * Before its first update, the toolbar has only a loading label, and [ActionToolbar.hasVisibleActions] is false.
 * After an update, the toolbar has nothing to show when each of its components is hidden or has an empty preferred size.
 * A change of the toolbar or of a component calls `revalidate`, which reaches the holder and lays out the tab again.
 */
private class TabToolbarRow(private val toolbar: ActionToolbar) : JPanel(BorderLayout()) {
  init {
    isOpaque = false
    add(toolbar.component, BorderLayout.CENTER)
  }

  private val hasContent: Boolean
    get() = toolbar.hasVisibleActions() && toolbar.component.components.any {
      it.isVisible && it.preferredSize.let { size -> size.width > 0 && size.height > 0 }
    }

  override fun getPreferredSize(): Dimension = if (hasContent) super.getPreferredSize() else Dimension(0, 0)

  override fun getMinimumSize(): Dimension = if (hasContent) super.getMinimumSize() else Dimension(0, 0)
}

/** The place of the toolbar in the tab of a contributor. */
internal const val TAB_TOOLBAR_PLACE = "UniversalFileChooserTabToolbar"

object UniversalFileChooser {
  @JvmStatic
  fun canUseIn(project: Project?): Boolean {
    return Registry.`is`("universal.file.chooser.is.enabled")
           && SystemProperties.getBooleanProperty("universal.file.chooser.is.enabled", true) != false
  }

  @JvmStatic
  fun create(project: Project?, parent: Component?, descriptor: FileChooserDescriptor): Dialog {
    val currProject = project ?: ProjectManager.getInstance().defaultProject
    return Dialog(currProject, parent, descriptor)
  }

  /**
   * Capable of choosing files in a local file system and in Docker/WSL containers.
   */
  @ApiStatus.Experimental
  class Dialog(
    val project: Project,
    private val parent: Component? = null,
    private val descriptor: FileChooserDescriptor,
    private val contributors: Collection<UniversalFileChooserContributor> = UniversalFileChooserContributor.EP_NAME.extensionList,
    private val persistLocation: Boolean = true,
    private val preselectPath: (suspend () -> Path?)? = null
  ) : DialogWrapper(project, parent, true, IdeModalityType.IDE), FileChooserDialog, PathChooserDialog, NioFileChooserDialog {
    private lateinit var mainPanel: Panel
    private var pathValidator: ThrowableConsumer<List<Path>, Exception>? = null

    init {
      init()
      title = descriptor.title ?: UIBundle.message("file.chooser.default.title")
      isKeepPopupsOpen = descriptor.isKeepPopupsOpen
    }

    override fun getDimensionServiceKey(): String? = if (persistLocation) "UniversalFileChooserDialog" else null

    override fun choose(project: Project?, vararg toSelect: VirtualFile?): Array<out VirtualFile> {
      val explicit = toSelect.firstOrNull()?.let { toNioPathForPreselect(it) }
      val chosen = chooseWithValidation(explicit) ?: return emptyArray()
      return chosen.toArray(VirtualFile.EMPTY_ARRAY)
    }

    @Suppress("OVERRIDE_DEPRECATION", "UsagesOfObsoleteApi")
    override fun choose(toSelect: VirtualFile?, callback: Consumer<in List<VirtualFile>>) {
      val explicit = toSelect?.let { toNioPathForPreselect(it) }
      deliverChosenFiles(
        chosen = chooseWithValidation(explicit),
        onChosen = { callback.consume(it.toMutableList()) },
        onCancelled = { (callback as? FileChooser.FileChooserConsumer)?.cancelled() },
      )
    }

    /**
     * Shows the dialog and returns the selected paths without a conversion to virtual files.
     * When [toSelect] is empty, preselects the path from [preselectPath].
     * Returns an empty list when the user cancels the dialog.
     */
    override fun choose(vararg toSelect: Path, preferLastOverToSelect: Boolean): List<Path> {
      val explicit = toSelect.firstOrNull()
      LOG.debug { "Dialog.choose(Path): explicit=$explicit, preferLast=$preferLastOverToSelect, preselectPath=${preselectPath != null}" }
      mainPanel.preselect(preferLastOverToSelect, explicit?.let { path -> suspend { path } } ?: preselectPath)
      return if (showAndGet()) getSelectedFiles() else emptyList()
    }

    /**
     * Shows the dialog and converts the selection to virtual files.
     * When [toPreselect] is null, preselects the path from [preselectPath].
     * Validates the result with [validateChosenFiles] before it returns the files.
     * When the validation fails, reopens the dialog and preselects the first selected file.
     * Returns null when the user cancels the dialog.
     */
    private fun chooseWithValidation(toPreselect: Path?): List<VirtualFile>? {
      var dialog = this
      var preselect = toPreselect
      while (true) {
        LOG.debug { "Dialog.chooseWithValidation: preselect=$preselect, preselectPath=${dialog.preselectPath != null}" }
        dialog.mainPanel.preselect(toSelect = preselect?.let { path -> suspend { path } } ?: dialog.preselectPath)
        if (!dialog.showAndGet()) return null
        val selection = dialog.getSelectedFiles()
        val chosen = toVirtualFiles(descriptor, project, selection)
        if (validateChosenFiles(descriptor, project, chosen)) return chosen
        preselect = selection.firstOrNull()
        LOG.debug { "Dialog.chooseWithValidation: the validation failed, reopening the dialog with $preselect" }
        dialog = Dialog(project, parent, descriptor, contributors, persistLocation)
      }
    }

    /**
     * Converts [file] to a NIO path to preselect. Returns null when the conversion fails.
     */
    private fun toNioPathForPreselect(file: VirtualFile): Path? {
      val path = runCatching { file.toNioPath() }
        .onFailure { e -> if (LOG.isDebugEnabled) LOG.debug("Dialog.choose(VirtualFile): cannot convert $file to a NIO path", e) }
        .getOrNull()
      LOG.debug { "Dialog.choose(VirtualFile): toSelect=$file, explicit=$path" }
      return path
    }

    override fun createCenterPanel(): JComponent {
      mainPanel = Panel(this.disposable, descriptor, project, ::doOKAction, ::setOKActionEnabled, contributors, preselectPath = preselectPath)
      return mainPanel
    }

    override fun getPreferredFocusedComponent(): JComponent? =
      if (::mainPanel.isInitialized) mainPanel.getPreferredFocusedComponent() else null

    override fun show() {
      super.show()
      FileChooserUsageCollector.log(this, descriptor, getSelectedFiles())
    }

    fun getSelectedFiles(): List<Path> = mainPanel.getSelectedFiles()

    override fun setPathValidator(validator: ThrowableConsumer<List<Path>, Exception>?) {
      pathValidator = validator
    }

    override fun doOKAction() {
      // Before confirming, resolve the path typed in the text field when it diverges from the tree selection
      mainPanel.confirmOk {
        val selection = getSelectedFiles()
        if (!validateSelectedPaths(selection)) return@confirmOk
        selection.firstOrNull()?.let { lastSelected ->
          FileChooserUtil.setLastOpenedFile(project, lastSelected)
        }
        performOkAction()
      }
    }

    /**
     * Checks [paths] with [pathValidator]. The validation can do I/O, so it runs on [Dispatchers.IO]
     * and shows a modal progress when it takes long.
     * When the validation fails, shows an error dialog and returns false. The file chooser then stays open.
     * A [PathValidationException] is an expected rejection. Other exceptions are logged as unexpected.
     */
    private fun validateSelectedPaths(paths: List<Path>): Boolean {
      val validator = pathValidator ?: return true
      if (paths.isEmpty()) return true
      try {
        val progressTitle = IdeBundle.message("universal.file.chooser.progress.validating.files")
        runWithModalProgressBlocking(ModalTaskOwner.component(contentPane), progressTitle) {
          withContext(Dispatchers.IO) { validator.consume(paths) }
        }
        return true
      }
      catch (e: PathValidationException) {
        LOG.debug { "Dialog.validateSelectedPaths: the validator rejected $paths: ${e.message}" }
        Messages.showErrorDialog(contentPane, e.message, title)
        return false
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.warn("Dialog.validateSelectedPaths: the validation of $paths failed unexpectedly", e)
        Messages.showErrorDialog(contentPane, e.message, title)
        return false
      }
    }

    private fun performOkAction() {
      super.doOKAction()
    }
  }

  /**
   * Passes [chosen] to [onChosen] when it holds at least one file. Otherwise, calls [onCancelled].
   * [chosen] is null when the user cancels the dialog.
   * It is empty when no selected path gives a VirtualFile.
   * Like the other file choosers, this keeps the callback contract of [FileChooser.chooseFiles].
   */
  internal fun <T> deliverChosenFiles(chosen: List<T>?, onChosen: (List<T>) -> Unit, onCancelled: () -> Unit) {
    if (chosen.isNullOrEmpty()) {
      onCancelled()
    }
    else {
      onChosen(chosen)
    }
  }

  /**
   * Converts [paths] to VirtualFiles through [toVirtualFile]. The VFS lookup does disk or EEL I/O,
   * so it runs on [Dispatchers.IO]. Callable from the EDT: there it shows a modal progress when the
   * lookup takes long, and no progress otherwise.
   */
  private fun toVirtualFiles(descriptor: FileChooserDescriptor, project: Project, paths: List<Path>): List<VirtualFile> {
    val title = IdeBundle.message("universal.file.chooser.progress.resolving.files")
    val resolved: List<VirtualFile> = if (ApplicationManager.getApplication().isDispatchThread) {
      val owner = if (project.isDefault) ModalTaskOwner.guess() else ModalTaskOwner.project(project)
      runWithModalProgressBlocking(owner, title) { resolveVirtualFiles(paths) }
    }
    else {
      runBlockingMaybeCancellable { resolveVirtualFiles(paths) }
    }
    return FileChooserUtil.getChosenFiles(descriptor, resolved)
  }

  /** Resolves every path in [paths] to a VirtualFile. The lookups run in parallel. */
  private suspend fun resolveVirtualFiles(paths: List<Path>): List<VirtualFile> = coroutineScope {
    paths.map { path -> async { toVirtualFile(path) } }.awaitAll().filterNotNull()
  }

  /** Resolves one [path] to a VirtualFile. The lookup runs on [Dispatchers.IO]. */
  private suspend fun toVirtualFile(path: Path): VirtualFile? {
    return withContext(Dispatchers.IO) {
      VfsUtil.findFile(path, true)
    }
  }

  /**
   * Checks [files] with [FileChooserDescriptor.validateSelectedFiles]. The validation can do I/O,
   * so it runs on [Dispatchers.IO]. Callable from the EDT: there it shows a modal progress when the
   * validation takes long, and no progress otherwise.
   * When the validation fails, shows an error dialog and returns false. When
   * [FileChooserDescriptor.withValidationErrorFilter] rejects the exception, rethrows it.
   */
  private fun validateChosenFiles(descriptor: FileChooserDescriptor, project: Project, files: List<VirtualFile>): Boolean {
    if (files.isEmpty()) return true
    val array = files.toArray(VirtualFile.EMPTY_ARRAY)
    val title = IdeBundle.message("universal.file.chooser.progress.validating.files")
    try {
      if (ApplicationManager.getApplication().isDispatchThread) {
        val owner = if (project.isDefault) ModalTaskOwner.guess() else ModalTaskOwner.project(project)
        runWithModalProgressBlocking(owner, title) {
          withContext(Dispatchers.IO) { descriptor.validateSelectedFiles(array) }
        }
      }
      else {
        runBlockingMaybeCancellable {
          withContext(Dispatchers.IO) { descriptor.validateSelectedFiles(array) }
        }
      }
      return true
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      if (!descriptor.isValidationErrorShown(e)) throw e
      val dialogTitle = descriptor.title ?: UIBundle.message("file.chooser.default.title")
      Messages.showErrorDialog(project, e.message, dialogTitle)
      return false
    }
  }

  internal class Panel @JvmOverloads constructor(
    disposable: Disposable,
    private val descriptor: FileChooserDescriptor,
    private val project: Project,
    okAction: Runnable,
    private val okEnabledUpdater: (Boolean) -> Unit = {},
    private val contributors: Collection<UniversalFileChooserContributor> = UniversalFileChooserContributor.EP_NAME.extensionList,
    private val extraToolbarActions: ActionGroup = DefaultActionGroup(),
    private val extraPopupActions: ActionGroup = DefaultActionGroup(),
    preselectPath: (suspend () -> Path?)? = null
  ) : JPanel(), FileBrowserPanel {

    private companion object {
      private val FILE_VIEW_KEY: Key<FileView?> = Key.create<FileView>("universalFileChooser.fileView")
      private const val LOCATIONS_PROPORTION_KEY = "universalFileChooser.locationsProportion"
      private const val LOCATIONS_DEFAULT_PROPORTION = 0.2f
      private const val SHOW_HIDDEN_FILES_KEY = "universalFileChooser.showHiddenFiles"
    }

    private val tabbedPane: JBTabbedPane
    private val fileViews: MutableList<FileView> = mutableListOf()

    @Suppress("OPT_IN_USAGE")
    private val scope = GlobalScope.childScope("UniversalFileChooser")

    private val renameAction = RenameFileAction(::getActiveFileView)

    private val deleteAction = DeleteFileAction(::getActiveFileView)

    /**
     * Access on EDT only. Allows to cancel outdated scheduled [preselect] requests
     */
    private var preselectRequestId = 0

    private val topToolbar: ActionToolbar
    private val toolbarActionGroup: DefaultActionGroup
    private val popupActionGroup: DefaultActionGroup
    private val effectiveContributors: Collection<UniversalFileChooserContributor>

    init {
      layout = BorderLayout()
      val properties = PropertiesComponent.getInstance()
      if (properties.isValueSet(SHOW_HIDDEN_FILES_KEY)) {
        descriptor.withShowHiddenFiles(properties.getBoolean(SHOW_HIDDEN_FILES_KEY, descriptor.isShowHiddenFiles))
      }
      val (toolbar, group) = createTopToolbar()
      topToolbar = toolbar
      toolbarActionGroup = group
      popupActionGroup = DefaultActionGroup(toolbarActionGroup, Separator.getInstance(), extraPopupActions)
      val defaultSize = Dimension(JBUI.scale(defaultWidth), JBUI.scale(defaultHeight))
      preferredSize = if (GraphicsEnvironment.isHeadless()) {
        defaultSize
      }
      else {
        val screenSize = Toolkit.getDefaultToolkit().screenSize
        Dimension(minOf(screenSize.width / 2, defaultSize.width), minOf(screenSize.height / 2, defaultSize.height))
      }
      tabbedPane = JBTabbedPane()
      val projectContrib = projectContributor(project, contributors)
      val localContrib = localContributor(contributors)
      val rootOwners = rootOwnerContributors(NioFileChooserUtil.getNioRoots(descriptor), contributors)
      val restrictedContributors: Set<UniversalFileChooserContributor>
      effectiveContributors = if (rootOwners.isNotEmpty()) {
        // The descriptor names the roots to show. The tree shows only these roots, so a tab that owns
        // none of them has nothing to show.
        restrictedContributors = emptySet()
        rootOwners
      }
      else if (descriptor.isEnvironmentRestricted) {
        val restricted = projectContrib ?: localContrib
        val primary = restricted?.let { listOf(it) } ?: contributors
        if (descriptor.isLocalFileSystem && localContrib != null && localContrib !in primary) {
          restrictedContributors = primary.toSet()
          primary + localContrib
        }
        else {
          restrictedContributors = primary.toSet()
          primary
        }
      }
      else {
        restrictedContributors = emptySet()
        contributors
      }
      for (contributor in effectiveContributors) {
        val restrictRoots = contributor in restrictedContributors
        val fileView = FileView(contributor, descriptor, disposable, project, okAction, scope, topToolbar, popupActionGroup, ::updateOkEnabled, restrictRoots,
                                foreignPathNavigator = { text -> navigateToForeignPath(contributor, text) })
        fileView.fileTree.onFilesDropped = { dropTarget, paths -> handleFilesDropped(fileView, dropTarget, paths) }
        fileViews.add(fileView)
      }
      // If there is a single tab available, don't show the tab itself, only its content panel.
      val contentComponent: JComponent = if (fileViews.size == 1) {
        fileViews[0].topComponent
      }
      else {
        for (fileView in fileViews) {
          tabbedPane.addTab(fileView.contributor.tabTitle, fileView.topComponent)
        }
        tabbedPane.addChangeListener {
          updateOkEnabled()
          topToolbar.updateActionsAsync()
        }
        tabbedPane
      }

      LOG.debug { "Panel.init: initial preselect, preselectPath=${preselectPath != null}" }
      preselect(toSelect = preselectPath)
      updateOkEnabled()

      if (leftPanel) {
        val splitter = OnePixelSplitter(false, LOCATIONS_PROPORTION_KEY, LOCATIONS_DEFAULT_PROPORTION)
        splitter.firstComponent = createLocationsPanel(project)
        splitter.secondComponent = contentComponent
        add(splitter, BorderLayout.CENTER)
      }
      else {
        val description = descriptor.description?.takeIf { it.isNotBlank() }
        val topPanel = panel {
          if (description != null) {
            row {
              cell(JBLabel(description).apply {
                foreground = UIUtil.getContextHelpForeground()
              }).align(AlignX.FILL)
            }
            separator()
          }
          row {
            cell(topToolbar.component).align(AlignX.LEFT)
          }
        }
        add(topPanel, BorderLayout.NORTH)
        topToolbar.targetComponent = this
        add(contentComponent, BorderLayout.CENTER)
      }

      disposable.whenDisposed {
        scope.cancel()
      }

      registerFocusPathAction(disposable)
      // The actions already hold the shortcuts of the platform Rename and Delete actions.
      renameAction.registerCustomShortcutSet(this, disposable)
      deleteAction.registerCustomShortcutSet(this, disposable)
    }

    private fun registerFocusPathAction(disposable: Disposable) {
      val action = ActionManager.getInstance().getAction("UniversalFileChooser.FocusPath") ?: return
      val shortcutSet = action.shortcutSet
      if (shortcutSet.shortcuts.isEmpty()) return
      object : DumbAwareAction() {
        override fun actionPerformed(e: AnActionEvent) {
          getActiveFileView()?.focusPathField()
        }
      }.registerCustomShortcutSet(shortcutSet, this, disposable)
    }

    private fun createTopToolbar(): Pair<ActionToolbar, DefaultActionGroup> {
      val homeAction = object : AnAction(
        IdeBundle.message("universal.file.chooser.action.home.text"),
        IdeBundle.message("universal.file.chooser.action.home.description"),
        AllIcons.Nodes.HomeFolder
      ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) {
          navigateToHome()
        }
      }

      val desktopAction = object : AnAction(
        IdeBundle.message("universal.file.chooser.action.desktop.text"),
        IdeBundle.message("universal.file.chooser.action.desktop.description"),
        AllIcons.Nodes.Desktop
      ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
          // Use the cached Desktop path resolved on Dispatchers.IO in FileView.init to avoid calling
          // read-lock-forbidden native lookups from the EDT (see IJPL-252593).
          e.presentation.isVisible = fileViews.any { it.desktopPath != null }
          e.presentation.isEnabled = true
        }

        override fun actionPerformed(e: AnActionEvent) {
          navigateToDesktop()
        }
      }

      val projectAction = if (FileChooserUtil.hasProjectDirShortcut(project)) object : AnAction(
        IdeBundle.message("universal.file.chooser.action.project.text"),
        IdeBundle.message("universal.file.chooser.action.project.description"),
        ProductIcons.getInstance().getProjectIcon()
      ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) {
          navigateToProject()
        }
      } else null

      val showHiddenAction = object : ToggleAction(
        IdeBundle.message("universal.file.chooser.action.show.hidden.text"),
        IdeBundle.message("universal.file.chooser.action.show.hidden.description"),
        AllIcons.Actions.ToggleVisibility
      ) {
        override fun isSelected(e: AnActionEvent): Boolean = getActiveFileView()?.fileTree?.areHiddensShown() == true

        override fun setSelected(e: AnActionEvent, state: Boolean) {
          getActiveFileView()?.fileTree?.showHiddens(state)
          PropertiesComponent.getInstance().setValue(SHOW_HIDDEN_FILES_KEY, state)
        }

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
      }

      val createDirectoryAction = object : AnAction(
        IdeBundle.message("universal.file.chooser.action.create.directory.text"),
        IdeBundle.message("universal.file.chooser.action.create.directory.description"),
        AllIcons.Actions.NewFolder
      ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

        override fun update(e: AnActionEvent) {
          val fileView = getActiveFileView()
          if (fileView == null) { e.presentation.isEnabled = false; return }
          val parent = fileView.fileTree.getNewFileParent()
          e.presentation.isEnabled = parent != null && parent.parent != null && Files.isDirectory(parent) && Files.isWritable(parent)
        }

        override fun actionPerformed(e: AnActionEvent) {
          val fileView = getActiveFileView() ?: return
          val parent = fileView.fileTree.getNewFileParent() ?: return
          val newFolderName = Messages.showInputDialog(
            UIBundle.message("create.new.folder.enter.new.folder.name.prompt.text"),
            UIBundle.message("new.folder.dialog.title"),
            Messages.getQuestionIcon(),
            "",
            null
          ) ?: return
          val failReason = fileView.fileTree.createNewFolder(parent, newFolderName)
          if (failReason != null) {
            Messages.showMessageDialog(
              UIBundle.message("create.new.folder.could.not.create.folder.error.message", newFolderName),
              UIBundle.message("error.dialog.title"),
              Messages.getErrorIcon()
            )
          }
        }
      }

      val refreshAction = object : AnAction(
        IdeBundle.message("universal.file.chooser.action.refresh.text"),
        IdeBundle.message("universal.file.chooser.action.refresh.description"),
        AllIcons.Actions.Refresh
      ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) {
          refresh()
        }
      }

      val actionGroup = DefaultActionGroup().apply {
        add(homeAction)
        add(desktopAction)
        if (projectAction != null) add(projectAction)
        addSeparator()
        add(createDirectoryAction)
        add(renameAction)
        add(deleteAction)
        addSeparator()
        add(refreshAction)
        add(showHiddenAction)
      }

      val toolbarGroup = DefaultActionGroup(actionGroup, Separator.getInstance(), extraToolbarActions)
      val toolbar = ActionManager.getInstance().createActionToolbar("UniversalFileChooserTopToolbar", toolbarGroup, true)
      return toolbar to actionGroup
    }

    private fun projectContributor(
      project: Project,
      contributors: Collection<UniversalFileChooserContributor> = this.contributors,
    ): UniversalFileChooserContributor? {
      val projectPath = project.guessedProjectPath() ?: return null
      return contributors.findOwner(projectPath)
    }

    /** The directory of the project that the chooser offers, see [FileChooserUtil.getProjectDir]. */
    private fun Project.guessedProjectPath(): Path? = FileChooserUtil.getProjectDir(this)?.toNioPathOrNull()

    private fun localContributor(contributors: Collection<UniversalFileChooserContributor>): UniversalFileChooserContributor? {
      val localHome = runCatching { Path.of(SystemProperties.getUserHome()) }.getOrNull() ?: return null
      return contributors.firstOrNull { it.ownsPath(localHome) }
    }

    private fun preselectProjectTab(project: Project) {
      if (fileViews.size <= 1) return
      val projectContributor = projectContributor(project, contributors)
      projectContributor?.let { contributor ->
        tabbedPane.indexOfTab(contributor.tabTitle)
          .takeIf { it >= 0 }?.let { tabbedPane.selectedIndex = it }
      }
    }

    /**
     * Navigates to the path from [toSelect], or to the default path when [toSelect] gives null.
     * When [preferLast] is `true`, navigates to the last opened path instead of the path from [toSelect].
     * A later call or a navigation cancels this request.
     *
     * Call it on the EDT. The returned job completes after the request schedules its navigation on the EDT.
     */
    fun preselect(preferLast: Boolean = false, toSelect: (suspend () -> Path?)?): Job {
      val requestId = ++preselectRequestId
      LOG.debug { "Panel.preselect #$requestId: scheduled, preferLast=$preferLast, toSelect=${toSelect != null}" }
      return scope.launch {
        withContext(Dispatchers.IO) {
          val requested = try {
            toSelect?.invoke()
          }
          catch (e: Exception) {
            rethrowControlFlowException(e)
            LOG.warn("Failed to compute the path to preselect", e)
            null
          }
          LOG.debug { "Panel.preselect #$requestId: requested=$requested" }
          val target = pathToSelect(requested, preferLast)
          if (target == null) {
            LOG.debug { "Panel.preselect #$requestId: no path to select" }
            return@withContext
          }
          val effective = if (descriptor is FileSaverDescriptor && Files.exists(target) && !Files.isDirectory(target)) {
            target.parent ?: target
          }
          else {
            target
          }
          runOnEdt {
            if (requestId != preselectRequestId) {
              LOG.debug { "Panel.preselect #$requestId: dropped $effective, because request #$preselectRequestId is newer" }
              return@runOnEdt
            }
            LOG.debug { "Panel.preselect #$requestId: navigating to $effective" }
            navigateToFile(effective, preselectPathText = true)
            if (requested == null) {
              preselectProjectTab(project)
            }
          }
        }
      }
    }

    private suspend fun pathToSelect(toSelect: Path?, preferLast: Boolean): Path? {
      // Use the last opened path only when one of the shown contributors owns it. The last path is
      // stored per project, and for the default project it can come from an unrelated chooser
      // whose environment is not shown here (see IJPL-254193).
      val last = NioFileChooserUtil.getLastOpenedPath(project)?.takeIf { effectiveContributors.findOwner(it) != null }
      if (last != null && (toSelect == null || preferLast || descriptor.getUserData(FileChooserDialog.PREFER_LAST_OVER_EXPLICIT) == true)) {
        LOG.debug { "Panel.pathToSelect: the last opened path $last, toSelect=$toSelect, preferLast=$preferLast" }
        return last
      }
      if (toSelect != null) {
        LOG.debug { "Panel.pathToSelect: the explicit path $toSelect" }
        return toSelect
      }
      if (!project.isDefault) {
        val projectPath = project.guessedProjectPath()
        if (projectPath != null) {
          LOG.debug { "Panel.pathToSelect: the project path $projectPath" }
          return projectPath
        }
      }
      val home = getHomeDirectory()
      LOG.debug { "Panel.pathToSelect: the home directory $home" }
      return home
    }


    override fun getSelectedFiles(): List<Path> {
      val fileView = getActiveFileView()
      return fileView?.getSelectedFiles() ?: emptyList()
    }

    /**
     * Confirms the current selection on OK. Delegates to the active [FileView], which resolves the
     * path typed in the text field when it diverges from the tree selection and only then runs
     * [proceed] (see [FileView.confirmSelection]).
     */
    internal fun confirmOk(proceed: () -> Unit) {
      val activeView = getActiveFileView()
      if (activeView == null) {
        proceed()
        return
      }
      activeView.confirmSelection {
        // The user can switch the tab during a mount. [proceed] confirms the selection of the active tab.
        if (getActiveFileView() === activeView) proceed()
      }
    }

    /**
     * Finds the tab that owns [text] and navigates that tab to the path. [source] is the contributor
     * of the tab that holds the text, and it is skipped. Returns the path, or null when no other tab
     * owns the text.
     *
     * Call it on a background thread, because a contributor parses the text. The navigation itself
     * runs on the EDT.
     */
    private fun navigateToForeignPath(source: UniversalFileChooserContributor, text: String): Path? {
      for (fileView in fileViews) {
        val contributor = fileView.contributor
        if (contributor === source) continue
        val path = runCatching { contributor.parsePresentablePath(text) }.getOrNull() ?: continue
        if (!runCatching { contributor.ownsPath(path) }.getOrDefault(false)) continue
        runOnEdt { navigateToFile(path) }
        return path
      }
      return null
    }

    internal fun navigateToFile(file: Path, preselectPathText: Boolean = false) {
      val index = fileViews.indexOfFirst { it.contributor.ownsPath(file) }
      if (index < 0) {
        LOG.debug { "Panel.navigateToFile: no tab owns $file" }
        return
      }

      // Cancel preselect requests scheduled before this navigation
      preselectRequestId++
      LOG.debug { "Panel.navigateToFile: $file in tab #$index, requests up to #${preselectRequestId - 1} are cancelled" }
      if (fileViews.size > 1) {
        tabbedPane.selectedIndex = index
      }
      val targetView = fileViews[index]
      if (preselectPathText) {
        targetView.requestPathTextPreselection()
      }
      targetView.navigateTo(file)
    }

    /**
     * Handles an OS file drop on [fileView].
     *
     * When the dropped files and the drop destination share a file system, the drop only navigates
     * to the first dropped file. When they differ, for example a local drop onto a non-local (WSL or
     * Docker) view, the files are copied to the destination directory through the EEL API.
     *
     * [dropTarget] is the tree node under the drop point, or null for a drop on an empty area.
     */
    private fun handleFilesDropped(fileView: FileView, dropTarget: Path?, paths: List<Path>) {
      if (paths.isEmpty()) return
      // Capture the destination candidate on the EDT before the background work starts.
      val candidate = dropTarget ?: fileView.fileTree.getSelectedFile()
      scope.launch {
        val destinationDir = withContext(Dispatchers.IO) { resolveDestinationDir(fileView, candidate) }
                             ?: return@launch
        val foreign = withContext(Dispatchers.IO) { DroppedFileCopy.isAcrossEnvironments(paths, destinationDir) }
        if (!foreign) {
          runOnEdt { navigateToFile(paths.first()) }
          return@launch
        }
        copyDroppedFiles(fileView, destinationDir, paths)
      }
    }

    private suspend fun resolveDestinationDir(fileView: FileView, candidate: Path?): Path? {
      if (candidate != null) {
        return if (Files.isDirectory(candidate)) candidate else candidate.parent
      }
      return runCatching { fileView.contributor.getRoots().firstOrNull()?.path }.getOrNull()
    }

    private suspend fun copyDroppedFiles(fileView: FileView, destinationDir: Path, paths: List<Path>) {
      var copied: List<Path> = emptyList()
      try {
        copied = DroppedFileCopy.copy(project, destinationDir, paths)
      }
      finally {
        // The tree must show the result also when the user cancels the copy, because the copy can
        // stop after some files.
        val done = copied
        runOnEdt {
          fileView.fileTree.updateTree()
          done.firstOrNull()?.let { navigateToFile(it) }
        }
      }
    }

    fun getPreferredFocusedComponent(): JComponent? = getActiveFileView()?.pathTextField

    private fun getActiveFileView(): FileView? {
      if (fileViews.size == 1) return fileViews[0]
      val component = tabbedPane.selectedComponent as? JComponent ?: return null
      return component.getUserData(FILE_VIEW_KEY)
    }

    internal fun refresh() {
      getActiveFileView()?.refresh()
    }

    /** Starts a normal load, for the tests. */
    @RequiresEdt
    internal fun reload() {
      getActiveFileView()?.loadRoots()
    }

    internal val finishedLoads: Int get() = getActiveFileView()?.finishedLoads ?: 0

    internal val isMountPollActive: Boolean get() = getActiveFileView()?.isMountPollActive == true

    /** The running [updateOkEnabled] computation. Only the last one updates the OK button. */
    private var okEnabledJob: Job? = null

    private fun updateOkEnabled() {
      okEnabledJob?.cancel()
      val activeView = getActiveFileView()
      if (activeView == null) {
        okEnabledUpdater(false)
        return
      }
      okEnabledJob = scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        okEnabledUpdater(activeView.computeOkEnabled())
      }
    }

    private data class LocationData(
      val icon: Icon,
      val text: @Nls String,
      val action: Runnable,
    )

    private fun createLocationsPanel(project: Project): JComponent {
      val locations = buildList {
        add(LocationData(
          icon = AllIcons.Nodes.HomeFolder,
          text = IdeBundle.message("universal.file.chooser.action.home.text"),
          action = { navigateToHome() }
        ))
        add(LocationData(
          icon = AllIcons.Nodes.Desktop,
          text = IdeBundle.message("universal.file.chooser.action.desktop.text"),
          action = { navigateToDesktop() }
        ))
        if (FileChooserUtil.hasProjectDirShortcut(project)) {
          add(LocationData(
            icon = AllIcons.Nodes.Project,
            text = IdeBundle.message("universal.file.chooser.location.project"),
            action = { navigateToProject() }
          ))
        }
      }
      val locationList = JBList(locations)
      locationList.selectionMode = ListSelectionModel.SINGLE_SELECTION
      locationList.cellRenderer = object : ColoredListCellRenderer<LocationData>() {
        override fun customizeCellRenderer(
          list: JList<out LocationData>,
          value: LocationData,
          index: Int,
          selected: Boolean,
          hasFocus: Boolean,
        ) {
          icon = value.icon
          append(value.text)
        }
      }
      locationList.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) {
          val index = locationList.locationToIndex(e.point)
          if (index >= 0) {
            locationList.model.getElementAt(index).action.run()
            locationList.clearSelection()
          }
        }
      })
      return panel {
        row {
          cell(locationList).align(AlignX.FILL)
        }
      }
    }

    private suspend fun getHomeDirectory(): Path? {
      val basePath = project.guessedProjectPath()
                     ?: findNonProjectBasePath()
                     ?: return null
      return basePath.asEelPath().descriptor.toEelApi().userInfo.home.asNioPath()
    }

    private fun navigateToHome() {
      val activeView = getActiveFileView() ?: return
      activeView.topComponent.cursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR)
      scope.launch {
        withContext(Dispatchers.IO) {
          val homePath = getHomeDirectory() ?: return@withContext
          runOnEdt {
            activeView.topComponent.cursor = Cursor.getDefaultCursor()
            navigateToFile(homePath)
          }
        }
      }
    }

    private suspend fun findNonProjectBasePath(): Path? {
      val localHome = Path.of(SystemProperties.getUserHome())
      if (effectiveContributors.find { c -> c.ownsPath(localHome) } != null) return localHome
      val activeView = getActiveFileView() ?: return null
      // The roots come from an asynchronous loadRoots() pass. Wait for it, because on a fresh
      // remote connection the preselection runs before the roots exist (see IJPL-254193).
      activeView.rootsLoaded.await()
      return activeView.roots.asSequence()
        .mapNotNull { runCatching { Path.of(it) }.getOrNull() }
        .firstOrNull()
    }

    private fun navigateToProject() {
      scope.launch {
        withContext(Dispatchers.IO) {
          val projectPath = project.guessedProjectPath() ?: return@withContext
          runOnEdt {
            navigateToFile(projectPath)
          }
        }
      }
    }

    private fun navigateToDesktop() {
      val targetView = getActiveFileView()?.takeIf { it.desktopPath != null }
                       ?: fileViews.firstOrNull { it.desktopPath != null }
                       ?: return
      targetView.topComponent.cursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR)
      scope.launch {
        withContext(Dispatchers.IO) {
          val desktopPath = targetView.desktopPath ?: targetView.contributor.getDesktopPath()
          if (desktopPath != null) {
            runOnEdt {
              targetView.topComponent.cursor = Cursor.getDefaultCursor()
              navigateToFile(desktopPath)
            }
          }
          else {
            runOnEdt { targetView.topComponent.cursor = Cursor.getDefaultCursor() }
          }
        }
      }
    }


    class FileView(
      val contributor: UniversalFileChooserContributor,
      descriptor: FileChooserDescriptor,
      disposable: Disposable,
      internal val project: Project,
      okAction: Runnable,
      val scope: CoroutineScope,
      private val topToolbar: ActionToolbar,
      popupActionGroup: ActionGroup,
      private val okEnabledUpdater: () -> Unit = {},
      restrictRootsToProjectEnvironment: Boolean = descriptor.isEnvironmentRestricted,
      /**
       * Hands a path that this tab does not own over to the tab that owns it. Returns the path when
       * another tab took it. Called on a background thread.
       */
      private val foreignPathNavigator: (String) -> Path? = { null },
    ) {
      internal val topComponent: JComponent

      /**
       * The toolbar of the actions of the contributor. It is null when the contributor has no actions,
       * and when [UniversalFileChooserContributor.getToolbarActions] throws.
       */
      internal val tabToolbar: ActionToolbar?

      /** The row of [tabToolbar] above the path field. It has no size while the toolbar has nothing to show. */
      internal val tabToolbarRow: JComponent?
      internal val fileTree: NioFileSystemTree
      internal val roots: MutableList<String> = mutableListOf()
      private val environmentRestricted: Boolean = restrictRootsToProjectEnvironment
      private val extensionFilter: List<String>? = descriptor.extensionFilter?.second
      private val pathFilter: Predicate<in Path>? = descriptor.pathFilter
      private val chooseFiles: Boolean = descriptor.isChooseFiles || descriptor.isChooseJarContents
      private val chooseFolders: Boolean = descriptor.isChooseFolders

      internal var fileToSelect: Path? = null

      /** Completed when the first [loadRoots] pass ends. After a load error, [roots] stays empty. */
      internal val rootsLoaded: CompletableDeferred<Unit> = CompletableDeferred()

      internal val pathTextField: NioPathTextField = NioPathTextField(
        scope,
        chooseFiles = descriptor.isChooseFiles,
        chooseArchives = descriptor.isChooseJarContents,
        showHidden = { fileTree.areHiddensShown() },
        pathParser = ::parseOwnedPath,
      )

      private fun parseOwnedPath(text: String): Path? =
        contributor.parsePresentablePath(text)?.takeIf { parsed ->
          runCatching { contributor.ownsPath(parsed) }.getOrDefault(false)
        }

      /**
       * One-shot flag (EDT only): when set, the next non-empty path-field update selects the whole
       * text so the user can type over the preselected path. Consumed on first apply. See IJPL-247112.
       */
      private var preselectPathText: Boolean = false

      /** Requests that the path field text be preselected on its next (initial) update. */
      fun requestPathTextPreselection() {
        preselectPathText = true
      }

      @Volatile
      private var pathTextFieldInvalid: Boolean = false

      /** The running path resolution started from the text field. Only the last one is kept. */
      @Volatile
      private var pathNavigationJob: Job? = null

      /**
       * EDT only: set while [updatePathField] writes the tree selection into the path field, so that
       * such a write does not start a new navigation (see IJPL-247114).
       */
      private var updatingPathFieldFromTree: Boolean = false

      /** EDT only: `true` when the user edited the path field after the last [updatePathField] call. */
      private var isPathFieldEdited: Boolean = false

      /**
       * EDT only: `true` while the navigation to an edited text runs. A load of the roots must not replace this text.
       * A selection of another file by the user replaces the text and ends this state.
       */
      private val isEditedPathPending: Boolean get() = isPathFieldEdited && pathNavigationJob?.isActive == true

      private companion object {
        private const val LOADING_CARD = "loading"
        private const val TREE_CARD = "tree"
        private const val PATH_SELECTION_ATTEMPTS = 3
      }

      private val cardLayout = CardLayout()
      private val defaultLoadingText = contributor.getCustomLoadingText() ?: IdeBundle.message("universal.file.chooser.label.loading")
      private val loadingLabel = JBLabel(defaultLoadingText, SwingConstants.CENTER)
      private val loadingProgressBar = JProgressBar().apply {
        isIndeterminate = true
        isVisible = false
      }
      private val retryLink = ActionLink(IdeBundle.message("universal.file.chooser.link.retry")) { retryLoadRoots() }.apply {
        isVisible = false
      }

      /** The running [loadRoots] pass. Only the last one updates the view. */
      @Volatile
      private var loadRootsJob: Job? = null
      private val contentPanel = JPanel(cardLayout)
      private val tree = Tree()
      private val defaultEmptyText: String = tree.emptyText.text

      /** What the tree shows from the last successful load, without icons. Only the EDT reads and writes it. */
      private var loadedSignature: List<RootSignature>? = null

      /**
       * Tells that a load with a loading card has not ended. A quiet load that replaces such a load runs as a normal load.
       * Only the EDT reads and writes it.
       */
      private var normalLoadPending: Boolean = false

      /** The number of loads that ended in the EDT part, for the tests. */
      @Volatile
      internal var finishedLoads: Int = 0
        private set

      internal val isMountPollActive: Boolean get() = cacheUpdateJob?.isActive == true

      val mountStatusCache: MutableMap<String, MountStatus> = ConcurrentHashMap()
      private val presentationCache: MutableMap<String, UniversalFileChooserContributor.Presentation> = ConcurrentHashMap()

      @Volatile
      private var cacheUpdateJob: Job? = null

      /** The mount in progress, or null. Only one mount runs at a time. */
      private val currentMount = MutableStateFlow<MountAttempt?>(null)

      /**
       * Cached Desktop directory path for the contributor.
       */
      @Volatile
      internal var desktopPath: Path? = null
        private set

      init {
        val descriptorCopy = FileChooserDescriptor(descriptor)

        // Resolve the Desktop directory eagerly on a background thread so that EDT action updates
        // never call into the read-lock-forbidden native lookup.
        scope.launch(Dispatchers.IO) {
          desktopPath = runCatching { contributor.getDesktopPath() }.getOrNull()
        }

        tree.isRootVisible = false
        tree.showsRootHandles = true
        // The tree must not expand a node whose expansion mounts a root.
        ClientProperty.put(tree, DefaultTreeUI.AUTO_EXPAND_FILTER, Function<Any, Boolean> { isMountingNode(it) })
        tree.selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
        updateEmptyText()
        tree.addTreeWillExpandListener(object : TreeWillExpandListener {
          override fun treeWillExpand(event: TreeExpansionEvent) {
            val virtualRoot = fileTree.getVirtualRoot(event.path)
            if (virtualRoot != null) {
              mountVirtualRootAndReload(virtualRoot)
              throw ExpandVetoException(event)
            }
            val isUnmounted = isUnderUnmountedRoot(event.path)
            if (isUnmounted ?: true) {
              val nioPath = NioFileSystemTree.getNioPath(event.path)
              if (nioPath != null && isUnmounted != null) {
                mountUnmountedRootAndReload(nioPath.root)
              }
              throw ExpandVetoException(event)
            }
          }

          override fun treeWillCollapse(event: TreeExpansionEvent) {}
        })
        fileTree = NioFileSystemTree(project, descriptorCopy, tree, contributor, scope)
        Disposer.register(disposable, fileTree)
        fileTree.addOkAction(okAction)
        fileTree.addListener(object : NioFileSystemTree.Listener {
          override fun selectionChanged(selection: List<Path?>) {
            // A reload of the roots can clear the selection. An edited text and a text with an error stay,
            // so that the user can continue to edit them.
            if (selection.isNotEmpty() || !pathTextFieldInvalid && !isPathFieldEdited) {
              updatePathField(selection)
            }
            okEnabledUpdater()
          }
        }, disposable)
        val scrollPane = ScrollPaneFactory.createScrollPane(fileTree.getTree())

        ComponentValidator(disposable)
          .withValidator(Supplier<ValidationInfo?> {
            if (pathTextFieldInvalid)
              ValidationInfo(IdeBundle.message("universal.file.chooser.invalid.path"), pathTextField)
            else null
          })
          .installOn(pathTextField)
        pathTextField.document.addDocumentListener(object : DocumentListener {
          override fun insertUpdate(e: DocumentEvent) {
            isPathFieldEdited = !updatingPathFieldFromTree
            setPathTextFieldError(false)
            // A paste (or a text drop) inserts more than one character at once. Resolve it at once and
            // navigate the tree to it, without waiting for Enter (see IJPL-247114).
            if (e.length > 1) {
              navigateToPastedPath()
            }
          }

          override fun removeUpdate(e: DocumentEvent) {
            isPathFieldEdited = !updatingPathFieldFromTree
            setPathTextFieldError(false)
          }

          override fun changedUpdate(e: DocumentEvent) {}
        })
        pathTextField.addKeyListener(object : KeyAdapter() {
          override fun keyPressed(e: KeyEvent) {
            if (e.isConsumed) return
            // Esc is intentionally not consumed here: it must close the dialog, like everywhere
            // else in the IDE, instead of only moving the focus to the tree (see IJPL-255128).
            if (e.keyCode == KeyEvent.VK_ENTER) {
              navigateToTextFieldPath(); e.consume()
            }
          }
        })
        pathTextField.addFocusListener(object : FocusAdapter() {
          override fun focusLost(e: FocusEvent) {
            if (e.isTemporary) return
            if (pathTextField.isCompletionPopupVisible) return
            // Only a move to the tree reverts the edited text. A move to a button, such as OK,
            // must keep the text, because the button acts on it.
            if (e.oppositeComponent !== fileTree.getTree()) return
            syncPathFieldWithTreeSelection()
          }
        })

        tree.addTreeSelectionListener {
          topToolbar.updateActionsAsync()
        }

        PopupHandler.installPopupMenu(tree, popupActionGroup, "UniversalFileChooserTreePopup")

        val loadingPanel = JPanel(VerticalLayout(JBUI.scale(4), SwingConstants.CENTER)).apply {
          add(loadingLabel)
          add(loadingProgressBar)
          add(retryLink)
        }
        contentPanel.add(JPanel(GridBagLayout()).apply { add(loadingPanel) }, LOADING_CARD)
        contentPanel.add(scrollPane, TREE_CARD)

        val mainPanel = panel {
          row {
            cell(pathTextField)
              .align(AlignX.FILL)
              .resizableColumn()
          }
          row {
            cell(contentPanel)
              .align(AlignX.FILL)
              .align(AlignY.FILL)
              .resizableColumn()
          }.resizableRow()
        }

        val toolbar = createTabToolbar()
        tabToolbar = toolbar
        tabToolbarRow = toolbar?.let { TabToolbarRow(it) }
        topComponent = if (tabToolbarRow == null) {
          mainPanel
        }
        else {
          JPanel(BorderLayout()).apply {
            add(tabToolbarRow, BorderLayout.NORTH)
            add(mainPanel, BorderLayout.CENTER)
          }
        }
        topComponent.putUserData(FILE_VIEW_KEY, this)

        scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
          try {
            contributor.rootChanges().conflate().collect {
              withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { loadRoots(isQuiet = true) }
            }
          }
          catch (e: Exception) {
            rethrowControlFlowException(e)
            LOG.warn("Failed to watch the root changes of ${contributor.tabTitle}", e)
          }
        }
        loadRoots()

      }

      /**
       * Asks the contributor one time for its actions. Returns null when there is no action or the contributor fails.
       * The toolbar has no border and no background. It does not wrap its actions into a chevron.
       */
      private fun createTabToolbar(): ActionToolbar? {
        val actions = try {
          contributor.getToolbarActions()
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          LOG.error("Failed to get the toolbar actions of ${contributor.tabTitle}", e)
          return null
        }
        if (actions.isEmpty()) return null
        val group = object : ActionGroup(), DumbAware {
          override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

          override fun getChildren(e: AnActionEvent?): Array<AnAction> = actions.toTypedArray()
        }
        val toolbar = ActionManager.getInstance().createActionToolbar(TAB_TOOLBAR_PLACE, group, true)
        toolbar.targetComponent = tree
        toolbar.layoutStrategy = ToolbarLayoutStrategy.NOWRAP_STRATEGY
        toolbar.component.border = JBUI.Borders.empty()
        toolbar.component.isOpaque = false
        return toolbar
      }

      private fun updateEmptyText() {
        tree.emptyText.text = contributor.getNoEntriesText() ?: defaultEmptyText
      }

      @RequiresEdt
      internal fun refresh() {
        fileTree.updateTree()
        loadRoots(isQuiet = true)
      }

      /**
       * Loads the roots. A quiet load shows no loading card. It keeps the tree when the roots stay the same
       * or when the load fails after an earlier success.
       *
       * Call it on the EDT. The switch of the cards takes the AWT tree lock. On another thread, this can deadlock
       * with the EDT (see IJPL-265397). The roots load on [Dispatchers.IO].
       */
      @RequiresEdt
      fun loadRoots(isQuiet: Boolean = false) {
        ThreadingAssertions.assertEventDispatchThread()
        val quiet = isQuiet && !normalLoadPending
        if (!quiet) normalLoadPending = true
        if (!quiet) cardLayout.show(contentPanel, LOADING_CARD)
        loadRootsJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
          val loadJob = coroutineContext.job
          withContext(Dispatchers.IO) {
            val allRoots = try {
              withLoadingProgress { getContributorRoots() }
            }
            catch (e: Exception) {
              rethrowControlFlowException(e)
              LOG.warn("Failed to load the roots of ${contributor.tabTitle}", e)
              withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
                if (loadRootsJob !== loadJob) return@withContext
                normalLoadPending = false
                finishedLoads++
                if (quiet && loadedSignature != null) return@withContext
                cacheUpdateJob?.cancel()
                loadedSignature = null
                showLoadingError(e)
                rootsLoaded.complete(Unit)
              }
              return@withContext
            }
            val realRoots = allRoots.filter { it.path != null }
            val presentations = mutableMapOf<String, UniversalFileChooserContributor.Presentation>()
            val mountStatuses = mutableMapOf<String, MountStatus>()
            for (root in realRoots) {
              val rootKey = root.path!!.invariantSeparatorsPathString
              val presentation = contributor.getPresentation(root.path!!)
              if (presentation != null) {
                presentations[rootKey] = presentation
              }
              mountStatuses[rootKey] = contributor.getMountStatus(root.path!!)
            }
            runOnEdt {
              if (loadRootsJob !== loadJob) return@runOnEdt
              normalLoadPending = false
              finishedLoads++
              updateEmptyText()
              val signature = allRoots.map { rootSignature(it, presentations, mountStatuses) }
              if (quiet && signature == loadedSignature) {
                if (!isMountPollActive) startCacheUpdates()
                cardLayout.show(contentPanel, TREE_CARD)
                return@runOnEdt
              }
              loadedSignature = signature
              roots.clear()
              roots.addAll(realRoots.map { it.path!!.invariantSeparatorsPathString })
              presentationCache.clear()
              presentationCache.putAll(presentations)
              mountStatusCache.clear()
              mountStatusCache.putAll(mountStatuses)
              fileTree.setRoots(allRoots)
              fileTree.updateTree()
              cardLayout.show(contentPanel, TREE_CARD)
              var pathToMount: Path? = null
              fileToSelect?.takeUnless { isEditedPathPending }?.let {
                val selection = if (it.root == it) {
                  allRoots.firstOrNull { root ->
                    root.path?.invariantSeparatorsPathString == it.invariantSeparatorsPathString
                  }?.path
                } else it
                if (selection != null) {
                  if (isUnmountedRoot(selection) == true) {
                    pathToMount = selection
                  }
                  else {
                    fileTree.select(selection) { fileTree.expand(selection, null) }
                  }
                }
              }
              fileToSelect = null
              okEnabledUpdater()
              startCacheUpdates()
              // The mount stops the poll, so it must start after the poll.
              pathToMount?.let { mountUnmountedRootAndReload(it.root, it) }
              rootsLoaded.complete(Unit)
            }
          }
        }
        loadRootsJob = job
        job.start()
      }

      @RequiresEdt
      private fun retryLoadRoots() {
        retryLink.isVisible = false
        loadRoots()
      }

      private suspend fun getContributorRoots(): List<UniversalFileChooserContributor.Root> {
        val basePath = if (environmentRestricted && !project.isDefault) project.guessProjectDir()?.toNioPathOrNull() else null
        return if (basePath != null) contributor.getFilteredRoots(basePath) else contributor.getRoots()
      }

      /**
       * Shows the progress that [action] reports in the loading card.
       */
      private suspend fun <T> withLoadingProgress(action: suspend () -> T): T = coroutineScope {
        val progressPipe = createProgressPipe()
        val progressUpdater = launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          updateLoadingProgress(null)
          progressPipe.progressUpdates().collect(::updateLoadingProgress)
        }
        try {
          progressPipe.collectProgressUpdates { action() }
        }
        finally {
          progressUpdater.cancel()
        }
      }

      @RequiresEdt
      private fun updateLoadingProgress(state: ProgressState?) {
        val text = state?.text
        loadingLabel.text = text ?: defaultLoadingText
        loadingProgressBar.isVisible = text != null
        loadingLabel.icon = null
        retryLink.isVisible = false
      }

      @RequiresEdt
      private fun showLoadingError(e: Exception) {
        loadingProgressBar.isVisible = false
        retryLink.isVisible = true
        loadingLabel.icon = AllIcons.General.Error
        val details = e.cause?.message ?: e.javaClass.simpleName
        loadingLabel.text = HtmlBuilder()
          .append(IdeBundle.message("universal.file.chooser.label.loading.failed"))
          .br()
          .append(details)
          .wrapWith(HtmlChunk.body().style("width: ${JBUI.scale(400)}px"))
          .wrapWith(HtmlChunk.html())
          .toString()
      }

      private fun startCacheUpdates() {
        cacheUpdateJob?.cancel()
        val changed = mutableSetOf<String>()
        cacheUpdateJob = scope.launch {
          while (true) {
            changed.clear()
            withContext(Dispatchers.IO) {
              for (root in roots) {
                val oldStatus = mountStatusCache[root]
                val newStatus = contributor.getMountStatus(Path.of(root))
                if (oldStatus != newStatus) {
                  mountStatusCache[root] = newStatus
                  if (oldStatus != null) {
                    changed.add(root)
                  }
                }
              }
            }
            changed.forEach { handleMountStatusChange(Path.of(it)) }
            delay(3.seconds)
          }
        }
      }

      /** Reacts to a new mount status of [root]. The mount poll calls it on a background thread, so the UI work runs on the EDT. */
      private suspend fun handleMountStatusChange(root: Path) {
        when (mountStatusCache[root.invariantSeparatorsPathString]) {
          MountStatus.Unmounted -> {
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
              collapseUnmountedRoot(root)
              topToolbar.updateActionsAsync()
              loadRoots()
            }
          }
          MountStatus.Mounted -> {
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
              loadRoots()
              topToolbar.updateActionsAsync()
            }
          }
          else -> {}
        }
      }

      fun getSelectedFiles(): List<Path> {
        return fileTree.getSelectedFiles().filterNotNull().filter { file ->
          isUnmountedRoot(file) == false
        }
      }

      /**
       * Computes whether the OK button can be enabled for the current selection. Call it on the
       * EDT: the tree selection is read there, and the file checks then run with pure NIO on
       * [Dispatchers.IO], so the EDT does not block.
       */
      internal suspend fun computeOkEnabled(): Boolean {
        // The path typed in the text field failed validation on the last OK attempt: keep OK
        // disabled until the user edits the field (see IJPL-253095 and setPathTextFieldError).
        if (pathTextFieldInvalid) return false
        val selected = getSelectedFiles()
        if (selected.isEmpty()) return false
        return withContext(Dispatchers.IO) {
          selected.all { file -> isSelectable(file, Files.isDirectory(file)) }
        }
      }

      /**
       * Whether the user can choose [file]. A directory is selectable when the descriptor allows
       * folders. The extension filter and the path filter apply to files only, like the legacy
       * [FileChooserDescriptor.isFileSelectable] (see IJPL-255793). Call it on a background
       * thread: the path filter can touch the file system.
       */
      private fun isSelectable(file: Path, isDirectory: Boolean): Boolean {
        if (file.parent == null) return false
        if (isDirectory) return chooseFolders
        if (!chooseFiles) return false
        if (pathFilter?.test(file) == false) return false
        val extensions = extensionFilter ?: return true
        val name = file.fileName?.toString() ?: return false
        return extensions.any { Strings.endsWithIgnoreCase(name, ".$it") }
      }

      internal fun canDeleteSelectedFile(): Boolean {
        val selected = fileTree.getSelectedFile() ?: return false
        if (roots.contains(selected.invariantSeparatorsPathString)) return false
        if (!Files.isWritable(selected)) return false
        return true
      }

      /**
       * Deletes the selected file after the user confirms it. Call it on the EDT.
       * The file checks and the deletion run with pure NIO on [Dispatchers.IO].
       * The confirmation shows on the EDT in the modality of the caller.
       */
      @RequiresEdt
      internal fun deleteSelectedFile() {
        val selected = fileTree.getSelectedFile() ?: return
        val nextSelection = fileTree.computeSelectionAfterDeletion()

        scope.launch(ModalityState.defaultModalityState().asContextElement()) {
          val isNonEmptyDirectory = withContext(Dispatchers.IO) {
            Files.isDirectory(selected) && runCatching { Files.list(selected).use { it.findAny().isPresent } }.getOrElse { false }
          }
          val confirmMessage = if (isNonEmptyDirectory) {
            IdeBundle.message("universal.file.chooser.action.delete.confirm.directory", selected.name)
          }
          else {
            IdeBundle.message("universal.file.chooser.action.delete.confirm", selected.name)
          }
          val confirmed = withContext(Dispatchers.EDT) {
            Messages.showYesNoDialog(
              confirmMessage,
              IdeBundle.message("universal.file.chooser.action.delete.text"),
              Messages.getWarningIcon()
            ) == Messages.YES
          }
          if (!confirmed) return@launch

          var failure: Exception? = null
          try {
            withBackgroundProgress(project, IdeBundle.message("universal.file.chooser.action.delete.progress.title", selected.name)) {
              withContext(Dispatchers.IO) {
                val deletionContext = currentCoroutineContext()
                reportRawProgress { reporter ->
                  deleteRecursively(selected, reporter, deletionContext)
                }
              }
            }
          }
          catch (e: CancellationException) {
            // The user cancelled the progress (or the dialog was disposed): reflect the partial deletion, then propagate.
            runOnEdt { fileTree.updateTree() }
            throw e
          }
          catch (e: Exception) {
            failure = e
          }
          runOnEdt {
            fileTree.updateTree()
            when {
              failure != null -> Messages.showErrorDialog(failure.message ?: "", IdeBundle.message("universal.file.chooser.action.delete.text"))
              nextSelection != null -> fileTree.select(nextSelection, null)
            }
          }
        }
      }

      private fun deleteRecursively(path: Path, reporter: RawProgressReporter, context: CoroutineContext) {
        context.ensureActive()
        if (Files.isDirectory(path) && !Files.isSymbolicLink(path)) {
          Files.newDirectoryStream(path).use { children ->
            for (child in children) {
              deleteRecursively(child, reporter, context)
            }
          }
        }
        reporter.text(IdeBundle.message("universal.file.chooser.action.delete.progress.deleting", path.fileName?.toString() ?: path.toString()))
        Files.delete(path)
      }

      private fun findRootPath(nioPath: Path): String? {
        return roots.firstOrNull { root -> nioPath.startsWith(root) }
      }

      private fun isUnmountedRoot(nioPath: Path): Boolean? {
        val rootPath = findRootPath(nioPath) ?: return false
        return mountStatusCache[rootPath]?.let{ it == MountStatus.Unmounted }
      }

      /**
       * Tells if an expansion of [node] mounts a root.
       * This holds for a virtual root, for a node under an unmounted root, and for a node under a root with an unknown status.
       */
      private fun isMountingNode(node: Any?): Boolean {
        if (node !is NioFileNode) return false
        if (fileTree.isVirtualRoot(node)) return true
        val nioPath = node.path ?: return false
        return isUnmountedRoot(nioPath) ?: true
      }

      private fun isUnderUnmountedRoot(treePath: TreePath): Boolean? {
        val nioPath = NioFileSystemTree.getNioPath(treePath) ?: return false
        return isUnmountedRoot(nioPath)
      }

      private fun collapseUnmountedRoot(path: Path) {
        val rootPath = findRootPath(path) ?: return
        val rowCount = tree.rowCount
        for (i in 0 until rowCount) {
          val treePath = tree.getPathForRow(i) ?: continue
          val nioPath = NioFileSystemTree.getNioPath(treePath) ?: continue
          if (nioPath.invariantSeparatorsPathString == rootPath) {
            tree.collapsePath(treePath)
            return
          }
        }
      }

      /**
       * Selects and expands [file]. When its root is unmounted, the function mounts the root first.
       * When the roots are not loaded yet, the next load of the roots does this.
       */
      @RequiresEdt
      internal fun navigateTo(file: Path) {
        if (isUnmountedRoot(file) == true) {
          fileToSelect = null
          mountUnmountedRootAndReload(file.root, file)
          return
        }
        fileToSelect = file
        // An earlier selection can end after the load. Then it expands the root and competes with the selection of the load.
        if (!rootsLoaded.isCompleted) return
        fileTree.select(file) { fileTree.expand(file, null) }
      }

      private fun focusTree() {
        fileTree.getTree().requestFocusInWindow()
      }

      internal fun focusPathField() {
        if (!pathTextField.isShowing) return
        pathTextField.requestFocusInWindow()
        pathTextField.selectAll()
      }

      /**
       * Confirms the current selection when the user clicks OK. When the text field holds another path,
       * the function mounts its unmounted root, selects the path and then runs [proceed].
       *
       * The function drops the confirmation when the text of the path field changed or a later navigation started.
       */
      @RequiresEdt
      internal fun confirmSelection(proceed: () -> Unit) {
        val text = getPathFieldText()
        val selectedPresentable = fileTree.getSelectedFile()?.let { contributor.getPresentablePath(it) }
        if (text.isEmpty() || text == selectedPresentable) {
          proceed()
          return
        }
        pathNavigationJob?.cancel()
        pathNavigationJob = scope.launch {
          val confirmationJob = coroutineContext.job
          withContext(Dispatchers.IO) {
            val path = findTypedPath(text, focusOnError = true) ?: return@withContext
            // The typed path must satisfy the descriptor, like the tree selection does: a directory
            // passes when folders are allowed, and the extension filter applies to files only.
            if (!isSelectable(path, runCatching { Files.isDirectory(path) }.getOrDefault(false))) {
              showTypedPathError(text, moveFocus = true)
              return@withContext
            }
            // [proceed] can show a modal dialog, so it must not run inside this coroutine.
            runOnEdt {
              if (!scope.isActive || pathNavigationJob !== confirmationJob || getPathFieldText() != text) return@runOnEdt
              setPathTextFieldError(false)
              fileTree.select(path) {
                fileTree.expand(path, null)
                proceed()
              }
            }
          }
        }
      }

      private fun navigateToTextFieldPath() {
        val text = getPathFieldText()
        if (text.isEmpty()) {
          setPathTextFieldError(false)
          updatePathField(fileTree.getSelectedFile()?.let { listOf(it) } ?: emptyList())
          focusTree()
          return
        }
        startPathNavigation(text, moveFocusToTree = true)
      }

      /**
       * Resolves the pasted text and navigates the tree to it. The focus stays in the path field, so
       * that the user can go on editing the pasted path.
       */
      private fun navigateToPastedPath() {
        if (updatingPathFieldFromTree) return
        val text = getPathFieldText()
        if (text.isEmpty()) return
        if (pathTextField.text != text) {
          // The document is locked while it notifies the listeners, so replace the text later.
          runOnEdt {
            if (getPathFieldText() == text) pathTextField.text = text
          }
        }
        startPathNavigation(text, moveFocusToTree = false)
      }

      /**
       * Returns the path field text without the leading and trailing spaces and double quotes. A
       * file manager, such as Windows Explorer, copies a path with double quotes around it.
       */
      private fun getPathFieldText(): String {
        val text = pathTextField.text.trim()
        if (text.length >= 2 && text.first() == '"' && text.last() == '"') {
          return text.substring(1, text.length - 1).trim()
        }
        return text
      }

      /**
       * Resolves [text] on [Dispatchers.IO] and selects the resulting path in the tree. An earlier
       * resolution is cancelled, because only the last text matters.
       *
       * The function drops the result when the text of the path field changed or a later navigation started.
       *
       * A reload of the tree can interrupt the selection, for example after a change in an expanded directory.
       * So the navigation selects the path again while the tree does not select it, at most [PATH_SELECTION_ATTEMPTS] times.
       */
      private fun startPathNavigation(text: String, moveFocusToTree: Boolean) {
        pathNavigationJob?.cancel()
        pathNavigationJob = scope.launch {
          withContext(Dispatchers.IO) {
            val path = findTypedPath(text, focusOnError = moveFocusToTree) ?: return@withContext
            val forceShowHidden = !fileTree.areHiddensShown() && hasHiddenSegment(path)
            // A cancelled job does not run this block, unlike a block of `runOnEdt`.
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
              if (getPathFieldText() != text) return@withContext
              setPathTextFieldError(false)
              if (moveFocusToTree) {
                focusTree()
              }
              if (forceShowHidden) {
                fileTree.showHiddens(true)
                PropertiesComponent.getInstance().setValue(SHOW_HIDDEN_FILES_KEY, true)
                topToolbar.updateActionsAsync()
              }
              repeat(PATH_SELECTION_ATTEMPTS) {
                // A selection by the user replaces the text, and the navigation must not take it away.
                if (getPathFieldText() != text) return@withContext
                if (fileTree.selectAndAwait(path)) {
                  fileTree.expand(path, null)
                  return@withContext
                }
              }
              fileTree.expand(path, null)
            }
          }
        }
      }

      /**
       * Returns the existing path that [text] names in this tab. When the path does not exist, the function mounts
       * its unmounted root, waits for the load of the roots and looks for the path again.
       *
       * Returns null when the path is still missing. Then another tab takes the text, or the path field shows the error.
       * Call it on a background thread.
       */
      private suspend fun findTypedPath(text: String, focusOnError: Boolean): Path? {
        val path = parseOwnedPath(text)
        var canOtherTabOwnPath = true
        if (path != null) {
          if (runCatching { Files.exists(path) }.getOrDefault(false)) {
            if (isMountedRootMissing(path)) loadRootsAndWait()
            return path
          }
          when (mountRootOf(path)) {
            TypedPathMount.NotNeeded -> if (isMountedRootMissing(path)) loadRootsAndWait()
            TypedPathMount.Ended -> {
              canOtherTabOwnPath = false
              loadRootsAndWait()
              if (runCatching { Files.exists(path) }.getOrDefault(false)) return path
            }
            TypedPathMount.NotMounted -> canOtherTabOwnPath = false
          }
        }
        val isCurrent = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { getPathFieldText() == text }
        if (!isCurrent) return null
        // Another tab can own the path, for example a WSL path pasted into the Local tab.
        // Switch to that tab instead of reporting an invalid path.
        if (canOtherTabOwnPath && foreignPathNavigator(text) != null) {
          runOnEdt { setPathTextFieldError(false) }
          return null
        }
        showTypedPathError(text, focusOnError)
        return null
      }

      /**
       * Tells if the root of [path] is mounted but the tree does not have it, for example because the tree shows it as a virtual root.
       * A file operation on a path can connect to its environment without a mount.
       */
      private suspend fun isMountedRootMissing(path: Path): Boolean {
        val root = path.root ?: return false
        if (isShownRoot(root)) return false
        return try {
          when (contributor.getMountStatus(root)) {
            MountStatus.Mounted -> true
            MountStatus.Permanent, MountStatus.Unmounted -> false
          }
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("Failed to get the mount status of $root", e)
          false
        }
      }

      /** Tells if the tree shows [root] as a real root. */
      private suspend fun isShownRoot(root: Path): Boolean =
        withContext(Dispatchers.UI + ModalityState.any().asContextElement()) { root.invariantSeparatorsPathString in roots }

      /** Shows the error of the path field, unless its text is no longer [text]. */
      private suspend fun showTypedPathError(text: String, moveFocus: Boolean) {
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          if (getPathFieldText() != text) return@withContext
          setPathTextFieldError(true)
          if (moveFocus && pathTextField.isShowing) {
            pathTextField.requestFocusInWindow()
          }
        }
      }

      /**
       * Mounts the root of [path] when its status is [MountStatus.Unmounted]. When another mount is in progress,
       * the function waits for its end and reads the status again. It does not repeat a mount of the same root
       * that failed or left the root unmounted.
       *
       * After [TypedPathMount.Ended], the caller must load the roots, which starts the mount poll again.
       * In the other cases, the function starts the poll when it stopped the poll.
       */
      private suspend fun mountRootOf(path: Path): TypedPathMount {
        val root = path.root ?: return TypedPathMount.NotNeeded
        var isOtherMountEnded = false
        while (true) {
          val status = try {
            contributor.getMountStatus(root)
          }
          catch (e: Exception) {
            rethrowControlFlowException(e)
            LOG.warn("Failed to get the mount status of $root", e)
            return if (isOtherMountEnded) TypedPathMount.Ended else TypedPathMount.NotNeeded
          }
          if (status != MountStatus.Unmounted) return if (isOtherMountEnded) TypedPathMount.Ended else TypedPathMount.NotNeeded

          var isPollNeeded = true
          val otherMount: MountAttempt
          try {
            when (val result = mountRoot(MountAttempt(root))) {
              MountResult.Completed -> {
                isPollNeeded = false
                return TypedPathMount.Ended
              }
              MountResult.StillUnmounted -> {
                // The contributor can show the root in a different way now, for example as a virtual root.
                isPollNeeded = false
                loadRootsAndWait()
                return TypedPathMount.NotMounted
              }
              is MountResult.Failed -> {
                // A real root shows the error itself. Another root can show it only through a new load of the roots.
                if (!isShownRoot(root)) {
                  isPollNeeded = false
                  loadRootsAndWait()
                }
                return TypedPathMount.NotMounted
              }
              is MountResult.Busy -> {
                // The other mount controls the poll.
                isPollNeeded = false
                otherMount = result.attempt
              }
            }
          }
          finally {
            if (isPollNeeded) runOnEdt { startCacheUpdates() }
          }
          currentMount.first { it !== otherMount }
          if (otherMount.root == root && otherMount.isRootLeftUnmounted) return TypedPathMount.NotMounted
          isOtherMountEnded = true
        }
      }

      /**
       * Loads the roots and waits until the tree shows them. When another load replaces this load, the function waits for that load.
       * The load starts also after a cancellation, because it starts the mount poll again.
       */
      private suspend fun loadRootsAndWait() {
        withContext(NonCancellable + Dispatchers.EDT + ModalityState.any().asContextElement()) { loadRoots() }
        do {
          val job = loadRootsJob
          job?.join()
        }
        while (loadRootsJob !== job)
      }

      private fun setPathTextFieldError(isError: Boolean) {
        if (pathTextFieldInvalid == isError) return
        pathTextFieldInvalid = isError
        ComponentValidator.getInstance(pathTextField).ifPresent { it.revalidate() }
        // Reflect the new validity in the OK button: disable it while the path is invalid, and
        // re-enable it (subject to the tree selection) once the user edits the field.
        okEnabledUpdater()
      }

      private fun hasHiddenSegment(path: Path): Boolean {
        var current: Path? = path
        while (current != null && current.parent != null) {
          if (runCatching { NioFileChooserUtil.isHidden(current) }.getOrDefault(false)) {
            return true
          }
          current = current.parent
        }
        return false
      }

      /**
       * Restores the path field text from the tree selection when the user leaves the field without
       * applying the edited text. A click on the node that is already selected fires no selection
       * change, so the field keeps the stale text (see IJPL-248859).
       */
      private fun syncPathFieldWithTreeSelection() {
        if (updatingPathFieldFromTree) return
        if (pathNavigationJob?.isActive == true) return
        val selection = fileTree.getSelectedFiles()
        val selected = selection.firstOrNull() ?: return
        if (getPathFieldText() == contributor.getPresentablePath(selected)) return
        setPathTextFieldError(false)
        updatePathField(selection)
      }

      private fun updatePathField(selection: List<Path?>) {
        val file = selection.firstOrNull()
        val text = file?.let { contributor.getPresentablePath(it) } ?: ""
        updatingPathFieldFromTree = true
        try {
          pathTextField.text = text
        }
        finally {
          updatingPathFieldFromTree = false
        }
        // On the initial preselection, select the whole text so the user can immediately type over
        // it (the field also receives the focus on dialog open, see IJPL-247112). The text is filled
        // asynchronously after navigation, so the selection is applied here, once, on the first
        // non-empty update rather than eagerly in getPreferredFocusedComponent().
        if (preselectPathText && text.isNotEmpty()) {
          preselectPathText = false
          pathTextField.selectAll()
        }
        else {
          pathTextField.caretPosition = text.length
        }
      }

      fun mountVirtualRootAndReload(virtualRoot: UniversalFileChooserContributor.Root) {
        val attempt = MountAttempt(root = null)
        if (!currentMount.compareAndSet(null, attempt)) return
        cacheUpdateJob?.cancel()
        topComponent.cursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR)
        scope.launch {
          try {
            val mountedPath = withContext(Dispatchers.IO) {
              contributor.mountVirtualRoot(virtualRoot)
            }
            val target = attempt.target ?: mountedPath
            if (target != null) {
              fileToSelect = target
            }
          }
          finally {
            runOnEdt {
              topComponent.cursor = Cursor.getDefaultCursor()
              currentMount.value = null
              loadRoots()
            }
          }
        }
      }

      /**
       * Mounts [root] and loads the roots. After the load, the tree selects and expands [target].
       * [target] is [root] or a path under it. When [target] does not exist after the mount, the tree selects [root].
       * When the user edits the path field during the mount, the selection does not replace the text.
       *
       * When another mount is in progress, a [target] other than [root] replaces the target of that mount.
       * When the mount fails, the root shows the error and the selection stays the same.
       * When the root stays unmounted, the tree does not expand [target], because the expansion would mount the root again.
       */
      @RequiresEdt
      fun mountUnmountedRootAndReload(root: Path, target: Path = root) {
        val attempt = MountAttempt(root, target)
        val initialText = pathTextField.text
        // The undispatched start takes the mount guard before this function returns.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
          when (val result = mountRoot(attempt)) {
            MountResult.Completed -> {
              val requested = attempt.target ?: root
              // The load of the roots mounts another root itself.
              val isAvailable = requested.root != root ||
                                withContext(Dispatchers.IO) { runCatching { Files.exists(requested) }.getOrDefault(false) }
              val isTextChanged = withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
                isPathFieldEdited && pathTextField.text != initialText
              }
              loadRootsAfterMount(when {
                                    isTextChanged -> null
                                    isAvailable -> requested
                                    else -> root
                                  })
            }
            MountResult.StillUnmounted -> loadRootsAfterMount(null)
            is MountResult.Failed -> runOnEdt { startCacheUpdates() }
            is MountResult.Busy -> if (target != root) result.attempt.target = target
          }
        }
      }

      private suspend fun loadRootsAfterMount(target: Path?) {
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          fileToSelect = target
          startCacheUpdates()
          loadRoots()
          fileTree.updateTree()
        }
      }

      /**
       * Mounts the root of [attempt] when its status is [MountStatus.Unmounted]. Only one mount runs at a time.
       *
       * The function shows the wait cursor and stops the mount poll. After a failure, it shows the error on the root.
       * The caller starts the poll again and loads the roots. Call it on any thread.
       */
      private suspend fun mountRoot(attempt: MountAttempt): MountResult {
        val root = requireNotNull(attempt.root) { "A virtual root has no path" }
        while (!currentMount.compareAndSet(null, attempt)) {
          currentMount.value?.let { return MountResult.Busy(it) }
        }
        try {
          cacheUpdateJob?.cancel()
          withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
            topComponent.cursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR)
          }
          val isMounted = withContext(Dispatchers.IO) {
            if (contributor.getMountStatus(root) != MountStatus.Unmounted) return@withContext true
            contributor.mount(root)
            contributor.getMountStatus(root) != MountStatus.Unmounted
          }
          if (isMounted) return MountResult.Completed
          attempt.isRootLeftUnmounted = true
          return MountResult.StillUnmounted
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("Failed to mount $root", e)
          attempt.isRootLeftUnmounted = true
          runOnEdt { showMountError(root, e) }
          return MountResult.Failed
        }
        finally {
          runOnEdt {
            topComponent.cursor = Cursor.getDefaultCursor()
            currentMount.value = null
          }
        }
      }

      /** Shows the message of [e] on [root]. A typed path can have a root that the tree does not show. Then the function does nothing. */
      @RequiresEdt
      private fun showMountError(root: Path, e: Exception) {
        if (!scope.isActive || root.invariantSeparatorsPathString !in roots) return
        fileTree.setRootError(root, e.localizedMessage ?: e.javaClass.simpleName)
      }

    }
  }

  @Suppress("ForbiddenInSuspectContextMethod") // ModalityState.any() is required.
  internal fun runOnEdt(runnable: Runnable) {
    ApplicationManager.getApplication().invokeLater(runnable, ModalityState.any())
  }

}

/**
 * A mount in progress. [root] is null for a virtual root.
 *
 * @param target the path to select after the mount. A later navigation can replace it. A mount for a typed path ignores it.
 */
private class MountAttempt(val root: Path?, @Volatile var target: Path? = null) {
  /** Tells that the mount failed or ended with an unmounted root. It stays `false` after a cancellation of the coroutine. */
  @Volatile
  var isRootLeftUnmounted: Boolean = false
}

/** The result of an attempt to mount a root. */
private sealed interface MountResult {
  /** The mount ended and the root is available, or the root did not need a mount. */
  data object Completed : MountResult

  /** The mount ended without an error, but the root is still unmounted. For example, the user cancelled the start of a container. */
  data object StillUnmounted : MountResult

  /** The contributor reported an error. */
  data object Failed : MountResult

  /** The mount [attempt] is in progress, so this attempt did nothing. */
  class Busy(val attempt: MountAttempt) : MountResult
}

/** The state of the root of a typed path after an attempt to make the path available. */
private enum class TypedPathMount {
  /** The root did not need a mount. */
  NotNeeded,

  /** A mount ended, so the typed path can exist now. */
  Ended,

  /** The mount failed or left the root unmounted. */
  NotMounted,
}

/** What the tree shows for a root. It has no icon, so a new icon object does not count as a change. */
private data class RootSignature(
  val id: String,
  val path: Path?,
  val name: String,
  val comment: String?,
  val presentedName: String?,
  val presentedComment: String?,
  val mountStatus: MountStatus?,
)

private fun rootSignature(
  root: UniversalFileChooserContributor.Root,
  presentations: Map<String, UniversalFileChooserContributor.Presentation>,
  mountStatuses: Map<String, MountStatus>,
): RootSignature {
  val key = root.path?.invariantSeparatorsPathString
  val presentation = key?.let { presentations[it] }
  return RootSignature(root.id, root.path, root.presentation.presentableName, root.presentation.comment,
                       presentation?.presentableName, presentation?.comment, key?.let { mountStatuses[it] })
}

/**
 * Returns the contributors that own at least one path in [descriptorRoots].
 *
 * The result is empty when [descriptorRoots] is empty, or when no contributor owns a root. The caller
 * then keeps every contributor.
 */
internal fun rootOwnerContributors(
  descriptorRoots: Collection<Path>,
  contributors: Collection<UniversalFileChooserContributor>,
): List<UniversalFileChooserContributor> {
  if (descriptorRoots.isEmpty()) return emptyList()
  return contributors.filter { contributor ->
    descriptorRoots.any { root -> runCatching { contributor.ownsPath(root) }.getOrDefault(false) }
  }
}

@ApiStatus.Experimental
interface FileBrowserPanel {
  /**
   * Returns the files and/or directories currently selected in the active tab of the panel.
   */
  fun getSelectedFiles(): List<Path>
}

object FileBrowser {
  /**
   * Entry point for building an embeddable [FileBrowserPanel].
   *
   * The [parentDisposable] owns the panel's lifecycle: background loaders, listeners, and the
   * internal coroutine scope are released when it is disposed. Callers should not rely on any
   * dialog-close events.
   *
   * Typical usage:
   * ```
   * val panel = FileBrowser.builder(descriptor, parentDisposable)
   *   .forProject(myProject)
   *   .contributors(listOf(myContributor))
   *   .onDefaultAction { openSelected() }
   *   .toolbarActions(myToolbarGroup)
   *   .popupActions(myPopupGroup)
   *   .build()
   * ```
   *
   * @param descriptor        file chooser descriptor
   * @param parentDisposable  disposable owning the returned panel
   */
  @ApiStatus.Experimental
  @JvmStatic
  fun builder(descriptor: FileChooserDescriptor, parentDisposable: Disposable): Builder =
    Builder(descriptor, parentDisposable)

  /**
   * Fluent builder for an embeddable [FileBrowserPanel].
   *
   * Only [project], [descriptor], and [parentDisposable] are required; all other parameters have
   * reasonable defaults. Use [contributors] or [root] to restrict which tabs are shown, and
   * [toolbarActions] / [popupActions] to inject additional actions.
   *
   * @see FileBrowser.builder
   */
  @ApiStatus.Experimental
  class Builder internal constructor(
    private val descriptor: FileChooserDescriptor,
    private val parentDisposable: Disposable,
  ) {
    private var contributors: Collection<UniversalFileChooserContributor> = UniversalFileChooserContributor.EP_NAME.extensionList
    private var onDefaultAction: Runnable = Runnable {}
    private var toolbarActions: ActionGroup = DefaultActionGroup()
    private var popupActions: ActionGroup = DefaultActionGroup()
    private var project: Project = ProjectManager.getInstance().defaultProject

    /**
     * Sets the project for the builder.
     *
     * @param project the project to be associated with the builder, defaults to `ProjectManager.getInstance().defaultProject`
     */
    fun forProject(project: Project) {
      this.project = project
    }

    /**
     * Restricts the tabs shown in the panel to the given [contributors]. By default all registered
     * [UniversalFileChooserContributor] extensions are used.
     */
    fun contributors(contributors: Collection<UniversalFileChooserContributor>): Builder = apply {
      this.contributors = contributors
    }

    /**
     * Shortcut for a single contributor rooted at [root]: the panel will show only that contributor's
     * subtree starting at [root]. Returns `false` if no [UniversalFileChooserContributor] owns [root];
     * in that case the builder is left unchanged so callers can decide how to react.
     */
    fun root(root: Path): Boolean {
      val contributor = contributors.findOwner(root) ?: return false
      this.contributors = listOf(SingleRootContributor(contributor, root))
      return true
    }

    /**
     * Callback invoked when the user triggers the default action on the current selection
     * (Enter / double-click).
     */
    fun onDefaultAction(action: Runnable): Builder = apply {
      this.onDefaultAction = action
    }

    /**
     * Additional actions appended to the panel's top toolbar (after the built-in navigation actions).
     */
    fun toolbarActions(actions: ActionGroup): Builder = apply {
      this.toolbarActions = actions
    }

    /**
     * Additional actions appended to the tree's context popup (after the toolbar actions).
     */
    fun popupActions(actions: ActionGroup): Builder = apply {
      this.popupActions = actions
    }

    fun build(): FileBrowserPanel =
      Panel(parentDisposable, descriptor, project, onDefaultAction, {}, contributors, toolbarActions, popupActions)
  }
}
