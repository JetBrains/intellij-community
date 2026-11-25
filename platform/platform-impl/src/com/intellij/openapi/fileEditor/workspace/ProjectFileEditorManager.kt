// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import org.jetbrains.annotations.ApiStatus

/** The open and the close of one project, each in a suspend form and in a blocking form. */
@ApiStatus.Internal
interface ProjectFileEditorManager {
  companion object {
    /** The project manager of [project]. The cast fails in a light test and in a headless IDE, as the KDoc of the interface says. */
    @JvmStatic
    fun getInstance(project: Project): ProjectFileEditorManager = FileEditorManager.getInstance(project) as ProjectFileEditorManager

    /** The suspend form of [getInstance]. */
    suspend fun getInstanceAsync(project: Project): ProjectFileEditorManager {
      return project.serviceAsync<FileEditorManager>() as ProjectFileEditorManager
    }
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
}
