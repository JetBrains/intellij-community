// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.ProjectWorkspace
import com.intellij.openapi.workspace.workspace
import com.intellij.ui.docking.DockContainer
import org.jetbrains.annotations.ApiStatus
import java.awt.Component

/**
 * The editor tabs of all projects of a workspace. Until the trees join, a member with no window parameter answers for
 * the active project of the frame.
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
    fun getInstance(workspace: ProjectWorkspace): WorkspaceFileEditorManager = workspace.service()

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

  fun getAllComposites(file: VirtualFile): List<EditorComposite>
}
