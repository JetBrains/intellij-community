// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.EditorsSplittersStartupSkeleton
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.PreparedTabs
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.wm.ex.WindowManagerListener
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.ui.docking.DockContainer
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.MessageBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Component

// FIXME[khb]: per-project workaround, will be removed
//  This manager owns no tree. Each project manager keeps a tree of its own, and this manager finds the tree to answer from.
//  The future form: this manager owns the one tree of the workspace in `tree`, and each member reads it.
/**
 * Answers from the UI tree of the project manager of each project.
 * A member with no window parameter answers for the active project of the frame.
 */
@Suppress("NonDefaultConstructor")
internal class WorkspaceFileEditorManagerImpl(
  internal val workspace: Workspace,
  private val coroutineScope: CoroutineScope,
) : WorkspaceFileEditorManager {
  /**
   * The file editor manager of [project]. It creates the manager when [project] has none yet.
   * `null`: [project] is disposed, it has no file editor manager service, as a mock project, or its manager is not a
   * `FileEditorManagerImpl`, as in a light test.
   */
  internal fun managerOf(project: Project): FileEditorManagerImpl? {
    if (project.isDisposed) {
      return null
    }
    return project.serviceOrNull<FileEditorManager>() as? FileEditorManagerImpl
  }

  /** The bus of the workspace. */
  internal val messageBus: MessageBus
    get() = workspace.messageBus

  /** The publisher of the tab UI events on the bus of the workspace. `null` after the end of the workspace. */
  internal val tabUiPublisher: EditorTabUiListener?
    get() = if (workspace.isDisposed) null else messageBus.syncPublisher(EditorTabUiListener.TOPIC)

  // FIXME[khb]: per-project workaround, will be removed
  //  The future form: `tree`, the one tree of the workspace. It needs no project and is never `null`.
  /** The tree of the manager of [project]. `null`: [project] has no file editor manager. */
  internal fun treeOf(project: Project): ProjectEditorTree? = managerOf(project)?.editorTree

  private val compositeSelection = WorkspaceTreeSelection<EditorComposite> { it.project }

  private val editorSelection = WorkspaceTreeSelection<SelectionState> { it.composite.project }

  /** The selected editor of the main splitters that reported last. `null` with no selection. */
  internal val editorSelectionFlow: StateFlow<SelectionState?>
    get() = editorSelection.flow

  /** Takes the selected composite of the main splitters of [project]. A `null` clears only a composite of [project]. */
  internal fun reportComposite(project: Project, composite: EditorComposite?) {
    compositeSelection.report(project, composite)
  }

  /** Takes the selected editor of the main splitters of [project]. A `null` clears only a state of [project]. */
  internal fun reportSelection(project: Project, state: SelectionState?) {
    editorSelection.report(project, state)
  }

  /**
   * Takes the selection of the tree that the frame shows now: [composite] and [state]. A `null` [composite] clears the
   * selection, also a selection of another project. A [composite] with no [state] yet still loads its editors: its tree
   * reports the state when they are ready.
   */
  internal fun replaceSelection(composite: EditorComposite?, state: SelectionState?) {
    compositeSelection.replace(composite)
    if (composite == null || state != null) {
      editorSelection.replace(state)
    }
  }

  init {
    coroutineScope.launch {
      collectEditorSelectionChanges(editorSelection.flow, ::publishSelection)
    }
    // the tab selection of a tree does not change when the frame shows another tree, so the selection follows the frame
    ApplicationManager.getApplication().messageBus.connect(coroutineScope).subscribe(WindowManagerListener.TOPIC, object : WindowManagerListener {
      override fun onFramesChanged() {
      }

      override fun onActiveProjectChanged(frameOwner: Project, activeProject: Project) {
        if (!isFrameOfWorkspace(frameOwner)) {
          return
        }
        if (ApplicationManager.getApplication().isDispatchThread) {
          showSelectionOf(activeProject)
        }
        else {
          coroutineScope.launch(Dispatchers.EDT) {
            showSelectionOf(activeProject)
          }
        }
      }
    })
  }

  /** Takes the selection of the tree of [project]. A project with no file editor manager yet has no selection. */
  @RequiresEdt
  private fun showSelectionOf(project: Project) {
    val manager = if (project.isDisposed) null else project.serviceIfCreated<FileEditorManager>() as? FileEditorManagerImpl
    if (manager == null) {
      replaceSelection(composite = null, state = null)
    }
    else {
      manager.showTreeSelectionInWorkspace()
    }
  }

  // the frame of the workspace is the frame of the host project
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun isFrameOfWorkspace(frameOwner: Project): Boolean = !workspace.isDisposed && frameOwner === workspace.hostProject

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

  // FIXME[khb]: per-project workaround, will be removed
  //  A member with no window parameter answers only for the active project of the frame.
  //  The future form: no lookup of a manager. A member reads `tree`, which holds the tabs of each project.
  // the frame of the workspace is the frame of the host project, so the active project of the frame comes from it
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun activeManager(): FileEditorManagerImpl? = managerOf(IdeFrameGuests.activeProjectOf(workspace.hostProject))

  // FIXME[khb]: per-project workaround, will be removed
  //  A window belongs to the tree of one project manager.
  //  The future form: no such lookup. A window is in the one tree and holds the tabs of several projects.
  private fun managerOf(window: EditorWindow): FileEditorManagerImpl = window.owner.manager

  // FIXME[khb]: per-project workaround, will be removed
  //  Each member that calls it answers for the tree of the active project, and has an answer for no tree.
  //  The future form: `tree`. A member needs no answer for no tree.
  private fun activeTree(): ProjectEditorTree? = activeManager()?.editorTree

  // FIXME[khb]: per-project workaround, will be removed
  //  The future form: `tree`. Each window is in the one tree.
  private fun treeOf(window: EditorWindow): ProjectEditorTree? = managerOf(window).editorTree

  override val mainSplitters: EditorsSplitters?
    get() = activeTree()?.takeIf { it.initJob.isCompleted }?.mainSplitters

  /** Waits until the tree has its main splitters. With no tree, it returns at once. */
  internal suspend fun waitInitialization() {
    activeTree()?.waitInitialization()
  }

  override val dockContainer: DockContainer?
    get() = activeTree()?.dockContainer

  override fun getAllSplitters(): Set<EditorsSplitters> = activeTree()?.getAllSplitters() ?: emptySet()

  /** The splitters that got the focus last. `null`: no tree, or a call off the EDT. */
  internal fun getLastFocusedSplitters(): EditorsSplitters? = activeTree()?.getLastFocusedSplitters()

  /**
   * In the EDT, the splitters of the dock container that has the focus. On each other thread, the main splitters.
   * `null`: no tree, or the tree has no main splitters yet.
   */
  internal val activeSplitters: EditorsSplitters?
    get() = activeTree()?.takeIf { it.initJob.isCompleted }?.splitters

  override fun hasSplitOrUndockedWindows(): Boolean = activeTree()?.hasSplitOrUndockedWindows() == true

  override val windows: Array<EditorWindow>
    get() = activeTree()?.windows ?: emptyArray()

  override val currentWindow: EditorWindow?
    get() = activeTree()?.currentWindow

  override fun getSplittersFor(component: Component): EditorsSplitters? {
    return activeTree()?.takeIf { it.initJob.isCompleted }?.getSplittersFor(component)
  }

  override fun openTab(project: Project, request: EditorOpenRequest): kotlin.Pair<EditorWindow, EditorComposite>? {
    val composite = managerOf(project)?.openTabInEdt(request) ?: return null
    return windowOf(composite)?.let { it to composite }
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
    return treeOf(project)?.showTab(project, request, createComposite)
  }

  /**
   * Restores [state] of [project] into [splitters]: the splits, the windows, and one `setTabs` for each window. The manager
   * of [project] prepares each saved tab with [prepareTab], and the workspace never calls it for a composite.
   * [skeleton] is the root of the startup skeleton of [splitters], or `null`.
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
    treeOf(project)?.restoreTabs(splitters, state, requestFocus, isLazyComposite, prepareTab, skeleton)
  }

  /** The EDT step of the close of a project. It finds the windows of the composites of [project], and holds no rule. */
  @RequiresEdt
  internal fun closeTabsOf(project: Project, request: EditorCloseRequest): Boolean {
    return treeOf(project)?.closeTabsOf(project, request) ?: true
  }

  override fun windowOf(composite: EditorComposite): EditorWindow? {
    // FIXME[khb]: per-project workaround, will be removed
    //  It searches only the windows of the tree of the project of the composite.
    //  The future form: `tree.windows.firstOrNull { it.findTabByComposite(composite) != null }`.
    return managerOf(composite.project)?.windows?.firstOrNull { it.findTabByComposite(composite) != null }
  }

  override fun showTabs(window: EditorWindow, tabs: PreparedTabs): Boolean {
    // FIXME[khb]: per-project workaround, will be removed
    //  The window gives the tree of its project.
    //  The future form: `tree.showPreparedTabs(window, tabs)`.
    val tree = treeOf(window)
    if (tree == null) {
      tabs.release()
      return true
    }
    return tree.showPreparedTabs(window, tabs)
  }

  override fun setTabPinned(composite: EditorComposite, pinned: Boolean) {
    windowOf(composite)?.setFilePinned(composite, pinned)
  }

  /** Applies [value] to each tab of [composite]. */
  @RequiresEdt
  internal fun applyTabPresentation(composite: EditorComposite, value: EditorTabPresentation) {
    applyTabPresentation(windows = listOfNotNull(windowOf(composite)), composite = composite, value = value)
  }

  override val selectedComposite: EditorComposite?
    // FIXME[khb]: per-project workaround, will be removed
    //  The future form: `tree.currentWindow?.selectedComposite`.
    get() = activeManager()?.currentWindow?.selectedComposite

  override val selectedCompositeFlow: StateFlow<EditorComposite?>
    get() = compositeSelection.flow

  override val selectedComposites: List<EditorComposite>
    get() {
      // FIXME[khb]: per-project workaround, will be removed
      //  The future form: the same walk over the splitters of `tree`.
      val manager = activeManager()?.takeIf { it.initJob.isCompleted } ?: return emptyList()
      val activeSplitters = manager.splitters
      val allSplitters = listOf(activeSplitters) + manager.getAllSplitters().filter { it !== activeSplitters }
      return allSplitters.flatMap { splitters ->
        val currentWindow = splitters.currentWindow
        listOfNotNull(currentWindow) + splitters.windows().filter { it !== currentWindow }
      }.mapNotNull { it.selectedComposite }
    }

  override fun getTabSelectionHistory(): List<kotlin.Pair<EditorWindow, EditorComposite>> {
    // FIXME[khb]: per-project workaround, will be removed
    //  It gives the history of the active project only.
    //  The future form: `tree.getSelectionHistoryList()`, one history of the workspace.
    val history = activeManager()?.getSelectionHistoryList() ?: return emptyList()
    return history.mapNotNull { (file, window) -> window.getComposite(file)?.let { window to it } }
  }
}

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
