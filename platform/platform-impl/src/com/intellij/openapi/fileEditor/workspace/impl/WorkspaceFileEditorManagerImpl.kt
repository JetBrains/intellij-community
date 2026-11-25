// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.ui.docking.DockContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.awt.Component

/** Calls the `FileEditorManagerImpl` of the right project. It holds no tree yet. */
internal class WorkspaceFileEditorManagerImpl(
  private val workspace: Workspace,
  @Suppress("unused") private val coroutineScope: CoroutineScope,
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

  // FIXME[khb]: per-project workaround, will be removed
  //  A temporary flow. Before an active manager finishes its init, the getter has no splitters flow, and a StateFlow must hold a value.
  //  A collector that gets this flow does not see a later selection.
  //  The future form: `compositeSelection.flow`, one selection state of the workspace. The virtual branch fem-flows removes this flow.
  private val noSelectionFlow: StateFlow<EditorComposite?> = MutableStateFlow(null)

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
  //  The active project can have no manager, and then there is no tree.
  //  The future form: this manager creates `tree` on the first access, so `mainSplitters` and `getSplittersFor` do not throw.
  private fun noTree(): Nothing = error("No file editor tree in this workspace")

  override val mainSplitters: EditorsSplitters
    get() = activeManager()?.mainSplitters ?: noTree()

  /** Waits until the tree has its main splitters. With no tree, it returns at once. */
  internal suspend fun waitInitialization() {
    activeManager()?.waitInitialization()
  }

  override val dockContainer: DockContainer?
    get() = activeManager()?.dockContainer

  override fun getAllSplitters(): Set<EditorsSplitters> = activeManager()?.getAllSplitters() ?: emptySet()

  /** The splitters that got the focus last. `null`: no tree, or a call off the EDT. */
  internal fun getLastFocusedSplitters(): EditorsSplitters? = activeManager()?.getLastFocusedSplitters()

  /**
   * In the EDT, the splitters of the dock container that has the focus. On each other thread, the main splitters.
   * `null`: no tree, or the tree has no main splitters yet.
   */
  internal val activeSplitters: EditorsSplitters?
    get() = activeManager()?.takeIf { it.initJob.isCompleted }?.splitters

  override fun unsplitAllWindow() {
    activeManager()?.unsplitAllWindow()
  }

  override val windowSplitCount: Int
    get() = activeManager()?.windowSplitCount ?: 0

  override fun hasSplitOrUndockedWindows(): Boolean = activeManager()?.hasSplitOrUndockedWindows() == true

  override val windows: Array<EditorWindow>
    get() = activeManager()?.windows ?: emptyArray()

  override var currentWindow: EditorWindow?
    get() = activeManager()?.currentWindow
    set(value) {
      activeManager()?.currentWindow = value
    }

  override fun getNextWindow(window: EditorWindow): EditorWindow? = managerOf(window).getNextWindow(window)

  override fun getPrevWindow(window: EditorWindow): EditorWindow? = managerOf(window).getPrevWindow(window)

  override fun createSplitter(orientation: Int, window: EditorWindow?) {
    if (window == null) {
      activeManager()?.createSplitter(orientation, null)
    }
    else {
      managerOf(window).createSplitter(orientation, window)
    }
  }

  override fun changeSplitterOrientation() {
    activeManager()?.changeSplitterOrientation()
  }

  override val isInSplitter: Boolean
    get() = activeManager()?.isInSplitter == true

  override fun hasOpenedFile(): Boolean = activeManager()?.hasOpenedFile() == true

  override fun getSplittersFor(component: Component): EditorsSplitters = activeManager()?.getSplittersFor(component) ?: noTree()

  override val activeSplittersComposites: List<EditorComposite>
    get() = activeManager()?.activeSplittersComposites ?: emptyList()

  override fun getAllComposites(file: VirtualFile): List<EditorComposite> = activeManager()?.getAllComposites(file) ?: emptyList()

  override suspend fun close(request: EditorCloseRequest): Boolean {
    return withContext(Dispatchers.EDT) {
      closeTabs(request)
    }
  }

  override fun openTab(project: Project, request: EditorOpenRequest): kotlin.Pair<EditorWindow, EditorComposite>? {
    return managerOf(project)?.openTabInEdt(request)
  }

  override fun closeTabs(request: EditorCloseRequest): Boolean {
    val projects = when (request) {
      is EditorCloseRequest.Composites -> request.composites.map { it.project }
      is EditorCloseRequest.File, is EditorCloseRequest.All -> null
    }
    val targets = projects?.distinct()?.mapNotNull { managerOf(it) }
      ?: (listOf(workspace.hostProject) + workspace.projects).distinct().mapNotNull { managerOf(it) }
    var result = true
    for (target in targets) {
      // each manager closes its tabs, also after a check of another manager kept a tab
      if (!target.closeInEdt(request)) {
        result = false
      }
    }
    return result
  }

  override fun windowOf(composite: EditorComposite): EditorWindow? {
    // FIXME[khb]: per-project workaround, will be removed
    //  It searches only the windows of the tree of the project of the composite.
    //  The future form: `tree.windows.firstOrNull { it.findTabByComposite(composite) != null }`.
    return managerOf(composite.project)?.windows?.firstOrNull { it.findTabByComposite(composite) != null }
  }

  override fun setTabPinned(composite: EditorComposite, pinned: Boolean) {
    windowOf(composite)?.setFilePinned(composite.file, pinned)
  }

  /** Applies [value] to each tab of [composite]. */
  internal fun applyTabPresentation(composite: EditorComposite, value: EditorTabPresentation) {
    val tab = windowOf(composite)?.findTabByComposite(composite) ?: return
    tab.setText(value.title)
    tab.setIcon(value.icon)
    tab.setTooltipText(value.tooltip)
    tab.setTabColor(value.backgroundColor)
    tab.setDefaultForegroundAndAttributes(value.foregroundColor, value.textAttributes)
  }

  override val selectedComposite: EditorComposite?
    // FIXME[khb]: per-project workaround, will be removed
    //  The future form: `tree.currentWindow?.selectedComposite`.
    get() = activeManager()?.currentWindow?.selectedComposite

  override val selectedCompositeFlow: StateFlow<EditorComposite?>
    // FIXME[khb]: per-project workaround, will be removed
    //  Each read gives the flow of the project that is active at the read. A collector does not follow a change of the active project.
    //  The future form: `compositeSelection.flow`.
    get() = activeManager()?.takeIf { it.initJob.isCompleted }?.mainSplitters?.currentCompositeFlow ?: noSelectionFlow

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
