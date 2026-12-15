// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.codeWithMe.ClientId
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.impl.DockableEditorContainerFactory
import com.intellij.openapi.fileEditor.impl.DockableEditorTabbedContainer
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorTabPresentationUtil
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.TabToOpenOnStartup
import com.intellij.openapi.fileEditor.impl.composite
import com.intellij.openapi.fileEditor.impl.isSingletonFileEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Pair
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockManager
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.StartupUiGate
import com.intellij.util.asDisposable
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent
import javax.swing.JTabbedPane

/** The one UI tree of a workspace, kept by the workspace manager. It holds the tabs of each member project. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ProjectEditorTree(
  val coroutineScope: CoroutineScope,
  /** The workspace manager that keeps this tree. */
  val workspaceManager: WorkspaceFileEditorManagerImpl,
  useUiInHeadlessMode: Boolean,
) {
  private val workspace: Workspace
    get() = workspaceManager.workspace

  // temporarily used during initialization
  val state: AtomicReference<LoadedEditorState?> = AtomicReference<LoadedEditorState?>()

  lateinit var mainSplitters: EditorsSplitters
    private set

  val initJob: Job

  /**
   * The host restored the saved layout of this tree, or has no saved layout. A member waits for it before it opens its
   * pending tabs.
   */
  val layoutRestored: CompletableDeferred<Unit> = CompletableDeferred()

  // before the init block, because the init block registers the dock factory in the unit test mode
  private var isDockFactoryRegistered = false

  private val dockable: Lazy<DockableEditorTabbedContainer> = lazy {
    DockableEditorTabbedContainer(
      splitters = mainSplitters,
      disposeWhenEmpty = false,
      coroutineScope = coroutineScope.childScope("DockableEditorTabbedContainer"),
    )
  }

  val selectionHistory: SelectionHistory = SelectionHistory()

  val splitterFlow: MutableSharedFlow<EditorsSplitters> = MutableSharedFlow<EditorsSplitters>(replay = 1, onBufferOverflow = BufferOverflow.DROP_LATEST)

  private val _closingProjects = MutableStateFlow<Set<Project>>(emptySet())

  /** The projects whose close started while this tree can still hold their tabs. The selection of the workspace skips their tabs. */
  val closingProjects: StateFlow<Set<Project>> = _closingProjects.asStateFlow()

  /** Makes the selection of the workspace skip each tab of [project] from now on. */
  fun addClosingProject(project: Project) {
    _closingProjects.update { it + project }
  }

  /** Forgets [project] after its tabs left this tree, so this tree keeps no reference to the closed project. */
  fun removeClosingProject(project: Project) {
    _closingProjects.update { it - project }
  }

  /** The editor dock container of this tree. `null` until [initJob] creates the main splitters. */
  val dockContainer: DockContainer?
    get() = if (initJob.isCompleted) dockable.value else null

  init {
    coroutineScope.launch {
      splitterFlow
        .flatMapLatest { it.currentWindowFlow }
        .flatMapLatest { editorWindow ->
          if (editorWindow == null) {
            return@flatMapLatest emptyFlow()
          }

          editorWindow.currentCompositeFlow.filterNotNull().map { SelectionHistory.Entry(it.project, it.file, editorWindow) }
        }
        .collect { item ->
          // addRecord not in EDT and do not depend on file editor creation
          selectionHistory.addRecord(item)
        }
    }

    if (ApplicationManager.getApplication().isUnitTestMode || useUiInHeadlessMode) {
      initJob = CompletableDeferred(value = Unit)
      mainSplitters = EditorsSplitters(tree = this, isMainTree = true, coroutineScope = coroutineScope)
      check(splitterFlow.tryEmit(mainSplitters))
      // no frame restores the saved windows here
      initDockableContentFactory()
    }
    else {
      initJob = coroutineScope.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
        val component = EditorsSplitters(tree = this@ProjectEditorTree, isMainTree = true, coroutineScope = coroutineScope)
        component.isFocusable = false
        InternalUICustomization.getInstance()?.configureEditorsSplitters(component)
        // prepare for toolwindow manager
        mainSplitters = component
        check(splitterFlow.tryEmit(component))
      }
    }
  }

  /** The main splitters and the saved editor state, once. The frame allocator restores the state, see `restoreEditors`. */
  suspend fun init(): kotlin.Pair<EditorsSplitters, EditorSplitterState?> {
    initJob.join()
    val savedState = state.getAndSet(null)?.splitterState
    if (savedState == null) {
      // no layout to restore, so a member opens its pending tabs at once
      layoutRestored.complete(Unit)
    }
    return mainSplitters to savedState
  }

  suspend fun waitInitialization() {
    initJob.join()
  }

  /**
   * Registers the one editor dock factory of this tree, one time. The registration restores the saved detached windows,
   * so the frame allocator calls it after the restore of the editors. A tree with no dock manager registers nothing.
   */
  // the workspace of the default project has no frame, and only its host project is the default project
  @OptIn(LegacyWorkspaceHostApi::class)
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun initDockableContentFactory() {
    if (isDockFactoryRegistered || workspace.hostProject.isDefault) {
      return
    }
    val dockManager = workspace.service<DockManager>()
    isDockFactoryRegistered = true
    val factoryScope = coroutineScope.childScope("DockableEditorContainerFactory")
    dockManager.register(DockableEditorContainerFactory.TYPE, DockableEditorContainerFactory(this, factoryScope), factoryScope.asDisposable())
  }

  val component: JComponent?
    get() = mainSplitters

  fun getAllSplitters(): Set<EditorsSplitters> {
    if (!initJob.isCompleted) {
      return emptySet()
    }

    val dockContainers = workspace.serviceIfCreated<DockManager>()?.containers ?: emptyList()
    if (dockContainers.isEmpty() || (dockContainers.singleOrNull() as? DockableEditorTabbedContainer)?.splitters === mainSplitters) {
      return setOf(mainSplitters)
    }

    // ordered
    val result = LinkedHashSet<EditorsSplitters>(dockContainers.size + 1)
    result.add(mainSplitters)
    for (container in dockContainers) {
      if (container is DockableEditorTabbedContainer) {
        result.add(container.splitters)
      }
    }
    return result
  }

  // the frame of the tree closes with the host project
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun getActiveSplittersAsync(): Deferred<EditorsSplitters?> {
    val result = CompletableDeferred<EditorsSplitters?>()
    val focusManager = IdeFocusManager.getGlobalInstance()
    focusManager.doWhenFocusSettlesDown {
      result.complete(if (workspace.hostProject.isDisposed) null else getDockContainer(focusManager.focusOwner)?.splitters ?: mainSplitters)
    }
    return result
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun getActiveSplitterSync(): EditorsSplitters {
    if (Registry.`is`("ide.navigate.to.recently.focused.editor", false)) {
      getLastFocusedSplitters()?.let { return it }
    }

    val focusManager = IdeFocusManager.getGlobalInstance()
    val focusOwner = focusManager.focusOwner
                     ?: KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
                     ?: focusManager.getLastFocusedFor(focusManager.lastFocusedIdeWindow)
    val container = getDockContainer(focusOwner)
                    ?: getDockContainer(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow)
    return container?.splitters ?: mainSplitters
  }

  private fun getDockContainer(focusOwner: Component?): DockableEditorTabbedContainer? {
    return workspace.serviceIfCreated<DockManager>()?.getContainerFor(focusOwner) { it is DockableEditorTabbedContainer } as DockableEditorTabbedContainer?
  }

  val windowSplitCount: Int
    get() = getActiveSplitterSync().splitCount

  fun hasSplitOrUndockedWindows(): Boolean = getAllSplitters().size > 1 || windowSplitCount > 1

  val windows: Array<EditorWindow>
    get() = getAllSplitters().flatMap(EditorsSplitters::windows).toTypedArray()

  val activeWindow: CompletableFuture<EditorWindow?>
    get() = getActiveSplittersAsync().asCompletableFuture().thenApply { it?.currentWindow }

  var currentWindow: EditorWindow?
    get() {
      if (!ClientId.isCurrentlyUnderLocalId || !initJob.isCompleted) {
        return null
      }
      if (!ApplicationManager.getApplication().isDispatchThread) {
        FileEditorManagerImpl.LOG.warn("Requesting getCurrentWindow() on BGT, returning null", Throwable())
        return null
      }
      return getActiveSplitterSync().currentWindow
    }
    set(window) {
      if (ClientId.isCurrentlyUnderLocalId) {
        getActiveSplitterSync().setCurrentWindow(window = window, requestFocus = true)
      }
    }

  fun findWindowInAllSplitters(file: VirtualFile): EditorWindow? {
    val activeCurrentWindow = getActiveSplitterSync().currentWindow
    if (activeCurrentWindow != null && FileEditorManagerImpl.isFileOpenInWindow(file, activeCurrentWindow)) {
      return activeCurrentWindow
    }

    for (splitters in getAllSplitters()) {
      for (window in splitters.windows()) {
        if (FileEditorManagerImpl.isFileOpenInWindow(file, window)) {
          return window
        }
      }
    }
    return null
  }

  /** [selectedEditorIn] gives the selected editor of the splitters, as the selection of the manager answers it. */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun getOrCreateCurrentWindow(file: VirtualFile, selectedEditorIn: (EditorsSplitters) -> FileEditor?): EditorWindow {
    val splitters = getActiveSplitterSync()
    val currentEditor = selectedEditorIn(splitters)
    val isSingletonEditor = isSingletonFileEditor(currentEditor)

    // If the selected editor is a singleton in a split window, prefer the sibling of that split window.
    // When navigating from a diff view, opened in a vertical split,
    // this makes a new tab open below/above the diff view, still keeping the diff in sight.
    if (isSingletonEditor) {
      val currentWindow = splitters.currentWindow
      if (currentWindow != null && currentWindow.inSplitter() &&
          currentWindow.tabCount == 1 &&
          currentWindow.selectedComposite?.selectedEditor === currentEditor) {
        currentWindow.siblings().firstOrNull()?.let {
          return it
        }
      }
    }

    val uiSettings = UISettings.getInstance()
    val useMainWindow = isSingletonEditor || uiSettings.openTabsInMainWindow
    val targetSplitters = if (useMainWindow) mainSplitters else splitters
    val targetWindow = targetSplitters.currentWindow
    if (targetWindow != null && uiSettings.editorTabPlacement == UISettings.TABS_NONE) {
      return targetWindow
    }
    return targetSplitters.getOrCreateCurrentWindow(file)
  }

  val splitters: EditorsSplitters
    get() = if (ApplicationManager.getApplication().isDispatchThread) getActiveSplitterSync() else mainSplitters

  fun getLastFocusedSplitters(): EditorsSplitters? {
    if (ApplicationManager.getApplication().isDispatchThread) {
      val splitters = getAllSplitters().toMutableList()
      if (!splitters.isEmpty()) {
        splitters.sortWith { o1, o2 ->
          o2.lastFocusGainedTime.compareTo(o1.lastFocusGainedTime)
        }
        return splitters[0]
      }
    }
    return null
  }

  /**
   * The composites of [file] in each splitters of this tree, of each project. The remote branch of a `ClientId` stays in
   * the manager.
   */
  fun getAllComposites(file: VirtualFile): List<EditorComposite> {
    // a window can hold a tab of the file for each project, so the lookup reads each tab
    return getAllSplitters().flatMap { splitters -> splitters.windows().flatMap { window -> window.composites().filter { it.file == file } } }
  }

  fun getSplittersFor(component: Component): EditorsSplitters {
    val dockContainer = workspace.service<DockManager>().getContainerFor(component) { it is DockableEditorTabbedContainer }
    return if (dockContainer is DockableEditorTabbedContainer) dockContainer.splitters else mainSplitters
  }

  fun getSelectionHistory(): List<Pair<VirtualFile, EditorWindow>> = getSelectionHistoryList().map { Pair(it.first, it.second) }

  fun getSelectionHistoryList(): Collection<kotlin.Pair<VirtualFile, EditorWindow>> =
    selectionHistory.getHistory().mapTo(LinkedHashSet()) { it.file to it.window }

  fun removeSelectionRecord(project: Project, file: VirtualFile, window: EditorWindow) {
    selectionHistory.removeRecord(project, file, window)
  }

  /** Opens the restored [openedFiles] in [window] at the startup. The manager counts the change of the open file set. */
  @RequiresEdt
  fun openTabsOnStartup(
    window: EditorWindow,
    requestFocus: Boolean,
    windowAdded: suspend () -> Unit,
    openedFiles: List<TabToOpenOnStartup>,
  ) {
    val tabs = openedFiles.map { it.tab }
    val tabToSelect = openedFiles.firstOrNull { it.isCurrentTab }?.tab

    window.tabbedPane.setTabs(tabs)

    if (tabs.isEmpty()) {
      return
    }

    window.selectTabOnStartup(
      tab = tabToSelect ?: tabs.first(),
      requestFocus = requestFocus,
      windowAdded = windowAdded,
    )

    for (tab in tabs) {
      restoredTabAdded(window, tab)
    }

    tabToSelect?.let {
      selectionHistory.addRecord(SelectionHistory.Entry(it.composite.project, it.composite.file, window))
    }
  }

  /** Tells the splitters of [window] about the restored [tab], records it in the selection history and starts its tab tasks. */
  @RequiresEdt
  fun restoredTabAdded(window: EditorWindow, tab: TabInfo) {
    val composite = tab.composite
    window.owner.afterFileOpen(file = composite.file)
    selectionHistory.addRecord(SelectionHistory.Entry(composite.project, composite.file, window))

    composite.coroutineScope.launch {
      StartupUiGate.awaitEditorsShown()
      val color = readAction { EditorTabPresentationUtil.getEditorTabBackgroundColor(composite.project, composite.file) }
      withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        tab.setTabColor(color)
      }
    }

    window.watchForTabActions(composite = composite, tab = tab)
  }

  /** Updates the tab placement and the tab limit of this tree, and the presentation of the files of [manager]. */
  fun createUiSettingsListener(manager: FileEditorManagerImpl): UISettingsListener = MyUISettingsListener(manager)

  /**
   * Gets notifications from UISetting component to track changes of RECENT_FILES_LIMIT
   * and EDITOR_TAB_LIMIT, etc. values.
   */
  private inner class MyUISettingsListener(private val manager: FileEditorManagerImpl) : UISettingsListener {
    @RequiresEdt
    override fun uiSettingsChanged(uiSettings: UISettings) {
      mainSplitters.revalidate()
      val allSplitters = getAllSplitters()
      for (splitters in allSplitters) {
        splitters.setTabPlacement(uiSettings.editorTabPlacement)
        splitters.trimToSize()

        // Tab layout policy
        if (uiSettings.scrollTabLayoutInEditor) {
          splitters.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT)
        }
        else {
          splitters.setTabLayoutPolicy(JTabbedPane.WRAP_TAB_LAYOUT)
        }
      }

      // "Mark modified files with asterisk"
      manager.updateOpenFilePresentations()

      // "Show full paths in window header"
      manager.scheduleUpdateAllFileNames()
      coroutineScope.launch {
        splitters.updateFrameTitle()
      }
    }
  }
}
