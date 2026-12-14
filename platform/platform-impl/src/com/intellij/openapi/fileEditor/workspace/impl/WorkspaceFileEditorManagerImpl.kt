// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.codeWithMe.ClientId
import com.intellij.openapi.application.EDT
import com.intellij.openapi.client.currentSessionOrNull
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.fileEditor.ClientFileEditorManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.EditorsSplittersStartupSkeleton
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.TabToOpenOnStartup
import com.intellij.openapi.fileEditor.impl.composite
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.PreparedTabs
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.platform.fileEditor.parseFileEntry
import com.intellij.platform.fileEditor.writeFileEntry
import com.intellij.platform.ide.ideFingerprint
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.MessageBus
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jdom.Element
import java.awt.Component
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent

/**
 * Owns the one tree of the workspace, its saved layout and the pending tabs of a member whose restore did not run.
 *
 * The state has the name of the old state of the project manager, so the layout that an older build saved loads.
 */
@State(name = "FileEditorManager", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)], getStateRequiresEdt = true)
@Suppress("NonDefaultConstructor")
internal class WorkspaceFileEditorManagerImpl(
  internal val workspace: Workspace,
  private val coroutineScope: CoroutineScope,
) : WorkspaceFileEditorManager, PersistentStateComponent<Element> {
  private val treeHolder: Lazy<ProjectEditorTree> = lazy { createTree() }

  /** The one tree. The first access creates it, and it lives as long as this manager. */
  internal val tree: ProjectEditorTree by treeHolder

  /** The saved layout that [loadState] gave before the tree exists. The tree takes it at its creation. */
  @Volatile
  private var loadedState: LoadedEditorState? = null

  /**
   * The preparation of the saved tabs of each member whose restore started, by its member key. The restore of the host
   * gives a live tab to each saved tab of such a member, and makes each other tab of a member pending.
   */
  private val readyMembers = ConcurrentHashMap<String, suspend (FileEntry, Deferred<Unit>) -> RestoredTab?>()

  /** `true` when [project] is the host project of the workspace. Only the host restores the saved layout. */
  @OptIn(LegacyWorkspaceHostApi::class)
  internal fun isHost(project: Project): Boolean = workspace.hostProject === project

  private val compositeSelection = MutableStateFlow<EditorComposite?>(null)

  private val editorSelection = MutableStateFlow<SelectionState?>(null)

  /** The selected editor of the main splitters of the tree. `null` with no selection. */
  internal val editorSelectionFlow: StateFlow<SelectionState?> = editorSelection.asStateFlow()

  /** The bus of the workspace. */
  internal val messageBus: MessageBus
    get() = workspace.messageBus

  /** The publisher of the tab UI events on the bus of the workspace. `null` after the end of the workspace. */
  internal val tabUiPublisher: EditorTabUiListener?
    get() = if (workspace.isDisposed) null else messageBus.syncPublisher(EditorTabUiListener.TOPIC)

  /** Tells the listeners that the tab UI holds [composite] no more. When no listener disposed it, this call disposes it. */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun releaseComposite(composite: EditorComposite) {
    tabUiPublisher?.compositeReleased(composite)
    if (!composite.isDisposeStarted) {
      Disposer.dispose(composite)
    }
  }

  init {
    coroutineScope.launch {
      collectEditorSelectionChanges(editorSelection, ::publishSelection)
    }
    ApplicationManager.getApplication().messageBus.connect(coroutineScope).subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosing(project: Project) {
        if (project in workspace.projects) {
          memberClosing(project)
        }
      }
    })
  }

  /**
   * Gives a change of the selection to the tab UI listeners, then to the workspace listeners. Each project manager takes
   * the side of its project from the change.
   */
  @RequiresEdt
  private fun publishSelection(oldState: SelectionState?, newState: SelectionState?) {
    tabUiPublisher?.selectionChanged(workspaceSelectionEvent(oldState, newState))
    if (!workspace.isDisposed) {
      publishWorkspaceSelection(workspace, oldState, newState)
    }
  }

  /** Tells the tab UI listeners and the workspace listeners about a pin change. */
  @RequiresEdt
  internal fun pinStateChanged(composite: EditorComposite) {
    tabUiPublisher?.tabPinStateChanged(composite)
    if (!workspace.isDisposed) {
      publishWorkspacePinChange(workspace, composite)
    }
  }

  override val mainSplitters: EditorsSplitters?
    get() = tree.takeIf { it.initJob.isCompleted }?.mainSplitters

  /** Waits until the tree has its main splitters. */
  internal suspend fun waitInitialization() {
    tree.waitInitialization()
  }

  override val dockContainer: DockContainer?
    get() = tree.dockContainer

  /** The editor dock container of the tree. `null` while the tree does not exist: this read creates no tree. */
  internal val dockContainerIfCreated: DockContainer?
    get() = if (treeHolder.isInitialized()) tree.dockContainer else null

  override fun getAllSplitters(): Set<EditorsSplitters> = tree.getAllSplitters()

  /** The splitters that got the focus last. `null`: a call off the EDT. */
  internal fun getLastFocusedSplitters(): EditorsSplitters? = tree.getLastFocusedSplitters()

  /**
   * In the EDT, the splitters of the dock container that has the focus. On each other thread, the main splitters.
   * `null`: the tree has no main splitters yet.
   */
  internal val activeSplitters: EditorsSplitters?
    get() = tree.takeIf { it.initJob.isCompleted }?.splitters

  override fun hasSplitOrUndockedWindows(): Boolean = tree.hasSplitOrUndockedWindows()

  override val windows: Array<EditorWindow>
    get() = tree.windows

  override val currentWindow: EditorWindow?
    get() = tree.currentWindow

  override fun getSplittersFor(component: Component): EditorsSplitters? = tree.takeIf { it.initJob.isCompleted }?.getSplittersFor(component)

  /** The init job of the tree. */
  internal val initJob: Job
    get() = tree.initJob

  /** The main splitters and the saved editor state, once. The frame allocator restores the state, see `restoreEditors`. */
  internal suspend fun init(): Pair<EditorsSplitters, EditorSplitterState?> = tree.init()

  /**
   * Shows the startup skeleton of the saved layout in the main splitters, see [EditorsSplitters.showStartupSkeleton].
   * The frame calls it when it puts the main splitters into the frame. The saved layout stays for [init].
   */
  @RequiresEdt
  internal fun showStartupSkeleton() {
    val loadedState = tree.state.get() ?: return
    tree.mainSplitters.showStartupSkeleton(state = loadedState.splitterState, savedState = loadedState.element)
  }

  internal val component: JComponent?
    get() = tree.component

  /** In the EDT, the splitters of the dock container that has the focus, else the main splitters. */
  internal val splitters: EditorsSplitters
    get() = tree.splitters

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun getActiveSplitterSync(): EditorsSplitters = tree.getActiveSplitterSync()

  internal val windowSplitCount: Int
    get() = tree.windowSplitCount

  internal val activeWindow: CompletableFuture<EditorWindow?>
    get() = tree.activeWindow

  /** Makes [window] the current window of its splitters. */
  internal fun setCurrentWindow(window: EditorWindow?) {
    tree.currentWindow = window
  }

  internal fun findWindowInAllSplitters(file: VirtualFile): EditorWindow? = tree.findWindowInAllSplitters(file)

  /** [selectedEditorIn] gives the selected editor of the splitters, as the selection of the manager answers it. */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun getOrCreateCurrentWindow(file: VirtualFile, selectedEditorIn: (EditorsSplitters) -> FileEditor?): EditorWindow {
    return tree.getOrCreateCurrentWindow(file, selectedEditorIn)
  }

  internal fun getSelectionHistory(): List<com.intellij.openapi.util.Pair<VirtualFile, EditorWindow>> = tree.getSelectionHistory()

  internal fun getSelectionHistoryList(): Collection<Pair<VirtualFile, EditorWindow>> = tree.getSelectionHistoryList()

  internal fun removeSelectionRecord(file: VirtualFile, window: EditorWindow) {
    tree.removeSelectionRecord(file, window)
  }

  /** Opens the restored [openedFiles] in [window] at the startup. */
  @RequiresEdt
  internal fun openTabsOnStartup(window: EditorWindow, requestFocus: Boolean, windowAdded: suspend () -> Unit, openedFiles: List<TabToOpenOnStartup>) {
    tree.openTabsOnStartup(window = window, requestFocus = requestFocus, windowAdded = windowAdded, openedFiles = openedFiles)
  }

  /** Updates the tab placement and the tab limit of the tree, and the presentation of the files of [manager]. */
  internal fun createUiSettingsListener(manager: FileEditorManagerImpl): UISettingsListener = tree.createUiSettingsListener(manager)

  /**
   * The tree of the workspace, in a child scope of this manager. A file editor manager that forces the UI in the headless
   * mode makes the tree create its splitters at once, see [forceUiInHeadlessMode].
   */
  private fun createTree(): ProjectEditorTree {
    val result = ProjectEditorTree(
      coroutineScope = coroutineScope.childScope("ProjectEditorTree"),
      workspaceManager = this,
      useUiInHeadlessMode = isUiForcedInHeadlessMode,
    )
    result.state.set(loadedState)
    loadedState = null
    deriveSelectionFrom(result)
    followSelectionWithActiveProject(result)
    return result
  }

  /**
   * Derives the selection of the workspace from the main splitters of [tree], one time for all members. A tab of a closing
   * project is no selection, see [ProjectEditorTree.closingProjects].
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private fun deriveSelectionFrom(tree: ProjectEditorTree) {
    val currentComposites = tree.splitterFlow
      .flatMapLatest { it.currentCompositeFlow }
      .combine(tree.closingProjects) { composite, closingProjects -> composite?.takeUnless { it.project in closingProjects } }
      .distinctUntilChanged()
    tree.coroutineScope.launch(Dispatchers.Unconfined) {
      currentComposites.collect { compositeSelection.value = it }
    }
    tree.coroutineScope.launch {
      currentComposites
        .flatMapLatest { composite ->
          if (composite == null) {
            return@flatMapLatest flowOf(null)
          }

          composite.selectedEditorWithProvider
            // IJPL-189399: selection change from one composite to the another de facto goes in three steps:
            // 1. The selection is set to the initial composite
            // 2. The new composite is added to the splitters, and it is now a selected composite. However, it's not initialized (selectedEditorWithProvider=null)
            // 3. Model is handled. The selection is set to the new file editor.
            // However, in monolith the second step is neglected via fast editor loading and `mapLatest`
            // In RD that's not true due to latency and overhead complexity. So, we've observed a second state, which breaks a history
            .dropWhile { it == null && !composite.isAvailable() }
            .mapLatest { fileEditorWithProvider ->
              fileEditorWithProvider?.let {
                SelectionState(composite = composite, fileEditorProvider = it)
              }
            }
        }
        .collect { editorSelection.value = it }
    }
  }

  /** Makes the project of the selected tab the active project of the frame. */
  private fun followSelectionWithActiveProject(tree: ProjectEditorTree) {
    tree.coroutineScope.launch(Dispatchers.Unconfined) {
      selectedCompositeFlow.collect { composite ->
        if (composite != null) {
          WindowManagerEx.getInstanceEx().setActiveProject(composite.project)
        }
      }
    }
  }

  @Volatile
  private var isUiForcedInHeadlessMode = false

  /** Makes the tree create its splitters at once in the headless mode. A file editor manager calls it before it reads the tree. */
  internal fun forceUiInHeadlessMode() {
    isUiForcedInHeadlessMode = true
  }

  /**
   * The close of the [project] of this workspace. The selection of the project goes. A closing member loses its tabs, and
   * the tabs of the other members stay. The host closes its own tabs.
   */
  internal fun memberClosing(project: Project) {
    if (treeHolder.isInitialized()) {
      tree.addClosingProject(project)
    }
    if (isHost(project) || workspace.isDisposed) {
      return
    }
    // a fill of the pending tabs of the member that waits stops, and a new manager of the member starts it again
    workspace.memberKey(project)?.let { readyMembers.remove(it) }
    if (treeHolder.isInitialized()) {
      closeTabsLeftOf(tree, project)
    }
  }

  /**
   * Closes each tab of [project] that is left in [tree], and forgets its closed tabs. The project close of the manager runs before, so in the normal case
   * no tab is left. Off the EDT the close runs later, with no listener of [project].
   */
  private fun closeTabsLeftOf(tree: ProjectEditorTree, project: Project) {
    if (EDT.isCurrentThreadEdt()) {
      closeTabsOf(tree, project)
      forgetClosedTabsOf(tree, project)
    }
    else {
      tree.coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        closeTabsOf(tree, project)
        forgetClosedTabsOf(tree, project)
      }
    }
  }

  /**
   * Removes the closed tabs of [project] from each window of [tree], and [project] from the closing projects of [tree].
   * Then [tree] keeps no reference to the closed project.
   */
  @RequiresEdt
  private fun forgetClosedTabsOf(tree: ProjectEditorTree, project: Project) {
    for (splitters in tree.getAllSplitters()) {
      for (window in splitters.windows()) {
        window.forgetClosedTabsOf(project)
      }
    }
    tree.removeClosingProject(project)
  }

  @RequiresEdt
  private fun closeTabsOf(tree: ProjectEditorTree, project: Project) {
    val composites = tree.windows.flatMap { window -> window.composites().filter { it.project === project }.toList() }.distinct()
    if (composites.isNotEmpty()) {
      recordPendingTabs(tree, project, composites)
      tree.closeTabsOf(project, EditorCloseRequest.Composites(composites, EditorClosePurpose.PROJECT_CLOSED, moveFocus = true))
    }
  }

  /** The saved layout of the one tree. `null` before the tree ends its initialization. */
  override fun getState(): Element? {
    if (!treeHolder.isInitialized() || !tree.initJob.isCompleted) {
      return null
    }
    val delayedStates = HashMap<EditorComposite, FileEntry>()
    for (project in workspace.projects) {
      fileEditorManagerOf(project)?.let { delayedStates.putAll(it.delayedEditorStates()) }
    }
    val state = Element("state")
    tree.mainSplitters.writeExternal(element = state, delayedStates = delayedStates)
    return state
  }

  override fun loadState(state: Element) {
    val splitterState = EditorSplitterState(state).takeIf { it.leaf != null || it.splitters != null }
    val editorState = splitterState?.let { LoadedEditorState(splitterState = it, element = state) }
    if (!treeHolder.isInitialized()) {
      loadedState = editorState
    }
    else {
      tree.state.set(editorState)
    }
  }

  /**
   * Shows the tab of [request] for [project], on the EDT, with no wait. It chooses the window, looks up the tab by the
   * project and the file, and calls [createComposite] at most one time, only for a new tab. `tree` is the scope of the
   * splitters of the chosen window. `null`: no composite.
   */
  @RequiresEdt
  internal fun showTab(
    project: Project,
    request: EditorOpenRequest,
    createComposite: (tree: CoroutineScope, fileEntry: FileEntry?) -> EditorComposite?,
  ): EditorComposite? {
    return tree.showTab(project, request, createComposite)
  }

  /**
   * Restores [state] of [project] into [splitters]: the splits, the windows, and one `setTabs` for each window. The manager
   * of [project] prepares each saved tab of [project] with [prepareTab], and the workspace never calls it for a composite.
   * A saved tab of a member whose restore started gets a live tab. Each other saved tab of a member becomes a pending tab
   * of its window. The restore of the main splitters ends the layout restore, also when it fails. [skeleton] is the root of
   * the startup skeleton of [splitters], or `null`.
   */
  internal suspend fun restoreTabs(
    project: Project,
    splitters: EditorsSplitters,
    state: EditorSplitterState,
    requestFocus: Boolean,
    isLazyComposite: Boolean,
    prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
    skeleton: EditorsSplittersStartupSkeleton.Node? = null,
  ) {
    try {
      tree.restoreTabs(project, splitters, state, requestFocus, isLazyComposite, prepareTab, readyMemberTab = readyMembers::get, skeleton = skeleton)
    }
    finally {
      if (splitters === tree.mainSplitters) {
        tree.layoutRestored.complete(Unit)
      }
    }
  }

  /**
   * Opens the pending tabs of the member [project] at their saved place. [prepareTab] of the manager of [project] prepares
   * each saved tab. It waits until the host restored the layout. A restore of the host that runs later gives each saved
   * tab of [project] a live tab with [prepareTab]. The host has no pending tabs, so nothing happens for it.
   */
  internal suspend fun openPendingTabsOf(
    project: Project,
    isLazyComposite: Boolean,
    prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
  ) {
    val memberKey = workspace.memberKey(project) ?: return
    readyMembers[memberKey] = prepareTab
    tree.layoutRestored.await()
    tree.restorePendingTabs(memberKey, isLazyComposite, prepareTab) { readyMembers[memberKey] === prepareTab }
  }

  /** The EDT step of the close of a project. It finds the windows of the composites of [project], and holds no rule. */
  @RequiresEdt
  internal fun closeTabsOf(project: Project, request: EditorCloseRequest): Boolean {
    if (request.purpose == EditorClosePurpose.PROJECT_CLOSED) {
      val composites = when (request) {
        is EditorCloseRequest.All -> null
        is EditorCloseRequest.File -> tree.getAllComposites(request.file)
        is EditorCloseRequest.Composites -> request.composites
      }
      recordPendingTabs(tree, project, composites)
    }
    return tree.closeTabsOf(project, request)
  }

  /**
   * Records each tab of the member [project] in [composites] as a pending tab of its window, before the close of the
   * member removes the tab. `null` [composites]: each tab of [project]. The index of a pending tab is its place among the
   * saved tabs of its window, live and pending. The host has no pending tabs.
   */
  @RequiresEdt
  private fun recordPendingTabs(tree: ProjectEditorTree, project: Project, composites: Collection<EditorComposite>?) {
    val memberKey = workspace.memberKey(project) ?: return
    val delayedStates = fileEditorManagerOf(project)?.delayedEditorStates() ?: emptyMap()
    for (window in tree.getAllSplitters().flatMap { it.windows() }) {
      val closingTabs = window.tabbedPane.tabs.tabs.filter { tab ->
        tab.composite.project === project && (composites == null || tab.composite in composites)
      }
      if (closingTabs.isEmpty()) {
        continue
      }
      // the saved tabs of the window in the order of the save, see `writeWindow`
      val places = ArrayList<Any>(window.tabbedPane.tabs.tabs)
      for (pendingTab in window.pendingTabs.sortedBy { it.index }) {
        places.add(pendingTab.index.coerceIn(0, places.size), pendingTab)
      }
      val pendingTabs = ArrayList<PendingTabEntry>()
      for ((index, place) in places.withIndex()) {
        if (place is PendingTabEntry) {
          pendingTabs.add(PendingTabEntry(memberKey = place.memberKey, index = index, element = place.element, fileEntry = place.fileEntry))
        }
        else if (place is TabInfo && place in closingTabs) {
          val element = writeFileEntry(project = project, tab = place, isSelected = place.composite === window.selectedComposite, delayedStates = delayedStates)
          pendingTabs.add(PendingTabEntry(memberKey = memberKey, index = index, element = element, fileEntry = parseFileEntry(element, ideFingerprint())))
        }
      }
      window.pendingTabs.clear()
      window.pendingTabs.addAll(pendingTabs)
    }
  }

  override fun windowOf(composite: EditorComposite): EditorWindow? {
    return tree.windows.firstOrNull { it.findTabByComposite(composite) != null }
  }

  override fun showTabs(window: EditorWindow, tabs: PreparedTabs): Boolean = tree.showPreparedTabs(window, tabs)

  override fun setTabPinned(composite: EditorComposite, pinned: Boolean) {
    windowOf(composite)?.setFilePinned(composite, pinned)
  }

  /** Applies [value] to each tab of [composite]. */
  @RequiresEdt
  internal fun applyTabPresentation(composite: EditorComposite, value: EditorTabPresentation) {
    applyTabPresentation(windows = listOfNotNull(windowOf(composite)), composite = composite, value = value)
  }

  override val selectedComposite: EditorComposite?
    get() = tree.currentWindow?.selectedComposite

  override val lastFocusedComposite: EditorComposite?
    get() {
      // A remote client has tabs of its own, see ClientFileEditorManager.
      if (!ClientId.isCurrentlyUnderLocalId) {
        return clientSelectedComposite()
      }
      val lastFocusedSplitters = getLastFocusedSplitters()
      return when {
        lastFocusedSplitters != null -> lastFocusedSplitters.currentWindow?.selectedComposite
        EDT.isCurrentThreadEdt() -> selectedComposite
        else -> selectedCompositeFlow.value
      }
    }

  override val selectedCompositeFlow: StateFlow<EditorComposite?> = compositeSelection.asStateFlow()

  /** The selected tab of the client of the current [ClientId], in the first project of the workspace that has one. */
  private fun clientSelectedComposite(): EditorComposite? {
    return workspace.projects.firstNotNullOfOrNull { project ->
      val session = project.currentSessionOrNull?.takeIf { !it.isLocal && !it.isDisposed }
      val clientManager = session?.serviceOrNull<ClientFileEditorManager>()
      clientManager?.getSelectedEditor()?.let(clientManager::getComposite)
    }
  }

  override val selectedComposites: List<EditorComposite>
    get() {
      val tree = tree.takeIf { it.initJob.isCompleted } ?: return emptyList()
      val activeSplitters = tree.splitters
      val allSplitters = listOf(activeSplitters) + tree.getAllSplitters().filter { it !== activeSplitters }
      return allSplitters.flatMap { splitters ->
        val currentWindow = splitters.currentWindow
        listOfNotNull(currentWindow) + splitters.windows().filter { it !== currentWindow }
      }.mapNotNull { it.selectedComposite }
    }

  override fun getTabSelectionHistory(): List<kotlin.Pair<EditorWindow, EditorComposite>> {
    val history = tree.getSelectionHistoryList()
    return history.mapNotNull { (file, window) -> window.getComposite(file)?.let { window to it } }
  }
}

/** The file editor manager of [project]. `null`: the manager of a light test, which has no tabs in the tree. */
internal fun fileEditorManagerOf(project: Project): FileEditorManagerImpl? = FileEditorManager.getInstance(project) as? FileEditorManagerImpl

/**
 * Publishes a change of the selection on the bus of [workspace]. The manager of the event is the manager of the new side.
 * It is the manager of the old side when the new side is empty.
 */
private fun publishWorkspaceSelection(workspace: Workspace, oldState: SelectionState?, newState: SelectionState?) {
  val manager = workspaceEventSource((newState ?: oldState)?.composite?.project) ?: return
  workspace.messageBus.syncPublisher(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER).selectionChanged(FileEditorManagerEvent(
    manager = manager,
    oldEditorWithProvider = oldState?.fileEditorProvider,
    newEditorWithProvider = newState?.fileEditorProvider,
  ))
}

/** Publishes a pin change of the tab of [composite] on the bus of [workspace]. */
private fun publishWorkspacePinChange(workspace: Workspace, composite: EditorComposite) {
  val manager = workspaceEventSource(composite.project) ?: return
  workspace.messageBus.syncPublisher(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER).filePinStateChanged(manager, composite.file)
}

/** The source of a workspace event of [project]. `null` for no project or a disposed project: then there is no event. */
private fun workspaceEventSource(project: Project?): FileEditorManager? {
  return if (project == null || project.isDisposed) null else FileEditorManager.getInstance(project)
}
