// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.ProjectWorkspace
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.ui.docking.DockContainer
import kotlinx.coroutines.CoroutineScope
import java.awt.Component

/** Calls the `FileEditorManagerImpl` of the right project. It holds no tree yet. */
internal class WorkspaceFileEditorManagerImpl(
  private val workspace: ProjectWorkspace,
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
}
