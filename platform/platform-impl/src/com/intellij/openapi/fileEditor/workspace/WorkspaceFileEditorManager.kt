// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabUiListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.workspace
import com.intellij.ui.docking.DockContainer
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus
import java.awt.Component

/**
 * The editor tabs of all projects of a workspace, in one tree. A window can hold tabs of several projects.
 *
 * The workspace manager owns the UI of the tabs: the main splitters, the windows, the editor dock containers, the
 * selection, the selection history and the saved layout. [FileEditorManager.getInstance] stays the service of one
 * project. That [ProjectFileEditorManager] owns the composites, their scopes, the lookup of the composites by file, the
 * editor providers and the events of its project.
 *
 * The tab UI publishes the UI events of the tabs of all projects on [EditorTabUiListener.TOPIC] of the workspace bus.
 * Each project manager subscribes for its life and takes the events of the tabs of its project. A tab of a project with
 * no manager leaves its window with no event.
 *
 * The selection is one state of the workspace. [selectedComposite] and [selectedCompositeFlow] can give a tab of each
 * project. A project manager answers its own selection from this state with a filter by its project, and answers `null`
 * when a tab of another project is selected. The workspace manager publishes `selectionChanged` and
 * `filePinStateChanged` on [com.intellij.openapi.fileEditor.FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER]. The project of the
 * selected tab becomes the active project of the frame. That change comes after the selection, not in the same call.
 *
 * When the tabs of two projects show the same title in one splitters, each tab with a project name gets the name of its
 * project before the title. A tab with no project name keeps its title. A product can show the name in another way, see
 * [EditorTabQualifierPresentation].
 *
 * A tooltip names the project of a tab in a workspace with member projects, except for a hidden guest.
 *
 * The [ProjectFileEditorManager] of each project owns its composites and the lookup by file.
 *
 * With no project manager, a member answers `null`, an empty value or `false`.
 */
@ApiStatus.Experimental
@ApiStatus.NonExtendable
interface WorkspaceFileEditorManager {
  companion object {
    @JvmStatic
    fun getInstance(workspace: Workspace): WorkspaceFileEditorManager = workspace.service()

    /** Gives the service of `project.workspace`. It creates the file editor manager of [project] first, so the service can answer for [project]. */
    @JvmStatic
    fun getInstance(project: Project): WorkspaceFileEditorManager {
      FileEditorManager.getInstance(project)
      return getInstance(project.workspace)
    }

    suspend fun getInstanceAsync(workspace: Workspace): WorkspaceFileEditorManager = workspace.serviceAsync()

    /** The suspend form of [getInstance] for a project. It creates the file editor manager of [project] first. */
    suspend fun getInstanceAsync(project: Project): WorkspaceFileEditorManager {
      project.serviceAsync<FileEditorManager>()
      return getInstanceAsync(project.workspace)
    }
  }

  /** The main splitters of the tree. `null`: the tree has no main splitters yet. */
  val mainSplitters: EditorsSplitters?

  val dockContainer: DockContainer?

  fun getAllSplitters(): Set<EditorsSplitters>

  fun hasSplitOrUndockedWindows(): Boolean

  val windows: Array<EditorWindow>

  val currentWindow: EditorWindow?

  /** The splitters that hold [component], else the main splitters. `null`: the tree has no main splitters yet. */
  fun getSplittersFor(component: Component): EditorsSplitters?

  /** The window that shows the tab of [composite]. `null`: no window shows it. */
  @RequiresEdt(generateAssertion = false)
  fun windowOf(composite: EditorComposite): EditorWindow?

  /**
   * Shows [tabs] in [window], the window of their prepare, in one EDT operation, with no suspension: the new composites,
   * the order of the changes, the tab that the `currentInTab` entry selects, and the presentation of each new tab. A kept
   * tab stays as the same tab. Each other tab closes with [EditorClosePurpose.PROGRAM], so copy the editor state of a
   * replaced composite before this call. A window with no tab after the switch goes. A disposed [window] gets no tab. This
   * call shows or releases each new composite of [tabs].
   *
   * `false`: [window] has a tab that no change names, or a change names a composite that [window] does not show. Then the
   * tabs of [window] do not change.
   */
  @ApiStatus.Internal
  @RequiresEdt
  fun showTabs(window: EditorWindow, tabs: PreparedTabs): Boolean

  /** Pins or unpins each tab of [composite]. */
  @RequiresEdt
  fun setTabPinned(composite: EditorComposite, pinned: Boolean)

  /** The selected composite of the current window. */
  @get:RequiresEdt(generateAssertion = false)
  val selectedComposite: EditorComposite?

  /** The selected composite of the main splitters. Any thread can read its value. */
  val selectedCompositeFlow: StateFlow<EditorComposite?>

  /**
   * The selected composite of the current window of the splitters that got the focus last. It can be a tab of each
   * project. With no focused splitters, it is [selectedComposite]: in the EDT the value of the tree, on each other thread
   * the value of [selectedCompositeFlow].
   *
   * Under the [com.intellij.codeWithMe.ClientId] of a remote client, it is the selected tab of that client, see
   * [com.intellij.openapi.fileEditor.ClientFileEditorManager]. The client has tabs of its own, outside of the tree.
   */
  @get:ApiStatus.Internal
  val lastFocusedComposite: EditorComposite?

  /** The selected composite of each window: the active splitters first, the current window first. */
  @get:RequiresEdt(generateAssertion = false)
  val selectedComposites: List<EditorComposite>

  /** The selection history of the tabs: the window and the composite of each entry, the last selected tab first. */
  fun getTabSelectionHistory(): List<kotlin.Pair<EditorWindow, EditorComposite>>
}
