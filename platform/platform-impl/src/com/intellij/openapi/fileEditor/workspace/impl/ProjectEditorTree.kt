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
import com.intellij.openapi.util.Pair
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.impl.dockManagerIfCreated
import com.intellij.util.StartupUiGate
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent
import javax.swing.JTabbedPane

// FIXME[khb]: per-project workaround, will be removed
//  Each project manager has a tree. The tree reads the project, the dock manager and the headless mode of its manager.
//  The future form: the one tree of a workspace, kept by the workspace manager, with the tabs of each member project:
//  `ProjectEditorTree(coroutineScope, workspaceManager, hostProject, useUiInHeadlessMode)`. It reads the dock manager of the host project.
/** The UI tree of one project manager. It lives as long as the scope of the manager. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ProjectEditorTree(val manager: FileEditorManagerImpl, val coroutineScope: CoroutineScope) {
  // temporarily used during initialization
  val state: AtomicReference<LoadedEditorState?> = AtomicReference<LoadedEditorState?>()

  lateinit var mainSplitters: EditorsSplitters
    private set

  val initJob: Job

  private val dockable: Lazy<DockableEditorTabbedContainer> = lazy {
    DockableEditorTabbedContainer(
      splitters = mainSplitters,
      disposeWhenEmpty = false,
      coroutineScope = coroutineScope.childScope("DockableEditorTabbedContainer"),
    )
  }

  val selectionHistory: SelectionHistory = SelectionHistory()

  private var contentFactory: DockableEditorContainerFactory? = null

  val splitterFlow: MutableSharedFlow<EditorsSplitters> = MutableSharedFlow<EditorsSplitters>(replay = 1, onBufferOverflow = BufferOverflow.DROP_LATEST)

  val dockContainer: DockContainer?
    get() = dockable.value

  init {
    coroutineScope.launch {
      splitterFlow
        .flatMapLatest { it.currentWindowFlow }
        .flatMapLatest { editorWindow ->
          if (editorWindow == null) {
            return@flatMapLatest emptyFlow()
          }

          editorWindow.currentCompositeFlow.filterNotNull().map { it.file to editorWindow }
        }
        .collect { item ->
          // addRecord not in EDT and do not depend on file editor creation
          selectionHistory.addRecord(item)
        }
    }

    if (ApplicationManager.getApplication().isUnitTestMode || manager.forceUseUiInHeadlessMode()) {
      initJob = CompletableDeferred(value = Unit)
      mainSplitters = createEditorsSplitters(manager = manager, coroutineScope = coroutineScope)
      check(splitterFlow.tryEmit(mainSplitters))
    }
    else {
      initJob = coroutineScope.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
        val component = createEditorsSplitters(manager = manager, coroutineScope = coroutineScope)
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
    return mainSplitters to state.getAndSet(null)?.splitterState
  }

  suspend fun waitInitialization() {
    initJob.join()
  }

  fun initDockableContentFactory() {
    if (contentFactory != null) {
      return
    }
    contentFactory = registerEditorDockFactory(manager, coroutineScope.childScope("DockableEditorContainerFactory"), manager)
  }

  val component: JComponent?
    get() = mainSplitters

  fun getAllSplitters(): Set<EditorsSplitters> {
    if (!initJob.isCompleted) {
      return emptySet()
    }

    val dockContainers = dockManagerIfCreated(manager.project)?.containers ?: emptyList()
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

  private fun getActiveSplittersAsync(): Deferred<EditorsSplitters?> {
    val result = CompletableDeferred<EditorsSplitters?>()
    val focusManager = IdeFocusManager.getGlobalInstance()
    focusManager.doWhenFocusSettlesDown {
      result.complete(if (manager.project.isDisposed) null else getDockContainer(focusManager.focusOwner)?.splitters ?: mainSplitters)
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

  private fun getDockContainer(focusOwner: Component?): DockableEditorTabbedContainer? = manager.dockContainerFor(focusOwner)

  @RequiresEdt
  fun hasPinnedEditorTab(file: VirtualFile): Boolean {
    return windows.any { window -> window.isFileOpen(file) && window.isFilePinned(file) }
  }

  @RequiresEdt
  fun setPinnedEditorTab(file: VirtualFile, pinned: Boolean) {
    windows.forEach { window ->
      if (window.isFileOpen(file)) {
        window.setFilePinned(file, pinned)
      }
    }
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

  /** The composites of [file] in each splitters of this tree. The remote branch of a `ClientId` stays in the manager. */
  fun getAllComposites(file: VirtualFile): List<EditorComposite> = getAllSplitters().flatMap { it.getAllComposites(file) }

  fun getSplittersFor(component: Component): EditorsSplitters {
    val dockContainer = DockManager.getInstance(manager.project).getContainerFor(component) { it is DockableEditorTabbedContainer }
    return if (dockContainer is DockableEditorTabbedContainer) dockContainer.splitters else mainSplitters
  }

  fun getSelectionHistory(): List<Pair<VirtualFile, EditorWindow>> = selectionHistory.getHistory().map { Pair(it.first, it.second) }

  fun getSelectionHistoryList(): Collection<kotlin.Pair<VirtualFile, EditorWindow>> = selectionHistory.getHistory()

  fun removeSelectionRecord(file: VirtualFile, window: EditorWindow) {
    selectionHistory.removeRecord(file, window)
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
      val composite = tab.composite
      window.owner.afterFileOpen(file = composite.file)
      selectionHistory.addRecord(composite.file to window)

      composite.coroutineScope.launch {
        StartupUiGate.awaitEditorsShown()
        val color = readAction { EditorTabPresentationUtil.getEditorTabBackgroundColor(composite.project, composite.file) }
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          tab.setTabColor(color)
        }
      }

      window.watchForTabActions(composite = composite, tab = tab)
    }

    tabToSelect?.let {
      selectionHistory.addRecord(it.composite.file to window)
    }
  }

  /** Updates the tab placement and the tab limit of this tree. */
  fun createUiSettingsListener(): UISettingsListener = MyUISettingsListener()

  /**
   * Gets notifications from UISetting component to track changes of RECENT_FILES_LIMIT
   * and EDITOR_TAB_LIMIT, etc. values.
   */
  private inner class MyUISettingsListener : UISettingsListener {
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
