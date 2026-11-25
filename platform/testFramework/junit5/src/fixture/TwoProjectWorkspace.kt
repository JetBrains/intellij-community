// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.workspace.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import kotlin.io.path.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

/**
 * The two projects of [twoProjectWorkspaceFixture], their managers and the workspace manager.
 * The host is the active project at the start.
 */
@TestOnly
class TwoProjectWorkspace internal constructor(
  val workspace: Workspace,
  /** The frame owner and the host of [workspace]. */
  val hostProject: Project,
  /** A frame guest of [hostProject]. */
  val memberProject: Project,
  /** The manager of [hostProject]. */
  val hostManager: FileEditorManagerImpl,
  /** The manager of [memberProject]. */
  val memberManager: FileEditorManagerImpl,
  val workspaceManager: WorkspaceFileEditorManager,
) {
  /** Gives the manager of [project]. The project must be [hostProject] or [memberProject]. */
  fun managerOf(project: Project): FileEditorManagerImpl {
    return when {
      project === hostProject -> hostManager
      project === memberProject -> memberManager
      else -> throw IllegalArgumentException("The project is not of this workspace: $project")
    }
  }

  /** Makes [project] the active project of the frame. */
  fun activate(project: Project) {
    WindowManagerEx.getInstanceEx().setActiveProject(project)
  }

  /** Writes a file under the base path of [project], with its parent directories, and gives its virtual file. */
  suspend fun createFile(project: Project, relativePath: String, text: String = "content of $relativePath"): VirtualFile {
    val path = Path(checkNotNull(project.basePath) { "The project has no base path: $project" }).resolve(relativePath)
    val file = withContext(Dispatchers.IO) {
      path.createParentDirectories()
      path.writeText(text)
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
    }
    return checkNotNull(file) { "Can't find $path" }
  }
}
