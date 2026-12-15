// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.runner

// @spec community/plugins/terminal/openspec/specs/start-directory/spec.md

import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.getRemoteProjectBaseNioPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.getContextualStartWorkingDirectory
import org.jetbrains.plugins.terminal.getUserHomePath
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.util.toExistentNioDirectory
import java.nio.file.Path

/**
 * The start directory of a new tab of [workspace] that requests no directory: the first existing directory of the
 * contextual directory, the Start directory, its default value, the folder of the primary project and the user home.
 */
internal suspend fun findStartDirectory(workspace: Workspace): Path {
  val options = TerminalWorkspaceOptionsProvider.getInstance(workspace)
  val primaryProject = workspace.projects.firstOrNull()
  return withContext(Dispatchers.IO) {
    contextualProjects(workspace).firstNotNullOfOrNull { getContextualStartWorkingDirectory(it)?.toString().toExistentNioDirectory("Contextual directory") }
    ?: options.startingDirectory?.toString().toExistentNioDirectory("Starting directory")
    ?: options.getDefaultStartingDirectory().toString().toExistentNioDirectory("Default starting directory")
    ?: primaryProject?.getRemoteProjectBaseNioPath()
    ?: getUserHomePath(primaryProject?.getEelDescriptor() ?: LocalEelDescriptor)
  }
}

/** [findStartDirectory] of the workspace of [project] for a caller that cannot suspend. */
internal fun findStartDirectoryBlocking(project: Project): Path = runBlockingMaybeCancellable { findStartDirectory(project.workspace) }

/** The project of the selected editor, then the primary project. A contextual directory follows the selected file. */
private fun contextualProjects(workspace: Workspace): List<Project> {
  val editorProject = workspace.serviceIfCreated<WorkspaceFileEditorManager>()?.selectedCompositeFlow?.value?.project
  return listOfNotNull(editorProject, workspace.projects.firstOrNull()).distinct()
}

/** The start options of the workspace of [project] and the start directory of a new tab, for a diagnostic message. */
internal fun describeStartDirectoryBlocking(project: Project): String = runBlockingMaybeCancellable {
  val options = TerminalWorkspaceOptionsProvider.getInstance(project)
  """
  Starting directory: ${options.startingDirectory}
  Default starting directory: ${options.getDefaultStartingDirectory()}
  Start directory of a new tab: ${findStartDirectory(project.workspace)}
  """.trimIndent()
}
