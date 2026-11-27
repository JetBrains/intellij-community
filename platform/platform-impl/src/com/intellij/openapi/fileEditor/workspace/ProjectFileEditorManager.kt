// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import org.jetbrains.annotations.ApiStatus

/**
 * The open, the close and the open set of one project. The open and the close have a suspend form and a blocking form.
 * A composite can be in the open set before a window shows it, so [WorkspaceFileEditorManager.windowOf] can give `null`.
 *
 * The project manager knows no UI. It loads with no frame, no window and no tab UI. It owns the composites of its
 * project. The scope of a composite is a child of the scope of the project manager, and the scope of the splitters of
 * the tab is its second parent. So a composite ends with its project or with its tree. The tree of
 * [com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager] shows the tabs of the project manager. A project with
 * no workspace has a tree of its own.
 *
 * A request names no window. [EditorOpenRequest.place] names the place of the tab. The project manager prepares an open
 * off the EDT, and goes to the EDT only for the Swing part. Each blocking open and close member of
 * [com.intellij.openapi.fileEditor.ex.FileEditorManagerEx] is a wrapper of this interface.
 *
 * [FileEditorManagerEx] implements this interface until it goes away.
 */
@ApiStatus.Internal
interface ProjectFileEditorManager {
  companion object {
    /** The project manager of [project]. */
    @JvmStatic
    fun getInstance(project: Project): ProjectFileEditorManager = FileEditorManagerEx.getInstanceEx(project)

    /** The suspend form of [getInstance]. */
    suspend fun getInstanceAsync(project: Project): ProjectFileEditorManager = FileEditorManagerEx.getInstanceExAsync(project)
  }

  val project: Project

  /**
   * The open of a file of [project]. Off the EDT it prepares the open. One EDT step shows the tab, and creates a
   * composite only for a new tab. Then it waits for the editors if [EditorOpenRequest.waitForAvailability] is `true`.
   * `EMPTY`: no editor.
   */
  suspend fun open(request: EditorOpenRequest): FileEditorComposite

  /** The same open for a caller that cannot suspend. On the EDT it shows the tab with no dispatch. */
  @RequiresBlockingContext
  fun openBlocking(request: EditorOpenRequest): FileEditorComposite

  /** Closes the tabs of the composites of [project] that [request] names. `false`: a pre-close check kept a tab. */
  suspend fun close(request: EditorCloseRequest): Boolean

  /** The same close for a caller that cannot suspend. On the EDT it closes with no dispatch. */
  @RequiresBlockingContext
  fun closeBlocking(request: EditorCloseRequest): Boolean

  /** `true` when [project] has an open composite of [file]. Any thread. */
  fun isFileOpen(file: VirtualFile): Boolean

  /** The open composites of [project], in the order of their open. Any thread. */
  val openComposites: List<EditorComposite>

  /** The open composites of [file] in [project], one for each tab. */
  fun getAllComposites(file: VirtualFile): List<EditorComposite>

  /** The open composite that holds [editor]. `null`: no open composite holds it. */
  fun getComposite(editor: FileEditor): EditorComposite?
}
