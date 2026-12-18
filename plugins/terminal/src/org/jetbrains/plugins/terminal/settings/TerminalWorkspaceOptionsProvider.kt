// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.settings

// @spec community/plugins/terminal/openspec/specs/settings/spec.md

import com.intellij.openapi.components.service
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.eel.EelDescriptor
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.settings.impl.TerminalWorkspaceOptionsProviderImpl
import java.nio.file.Path

/**
 * The start options of the new terminal tabs of a workspace: the Start directory and the shell command line, see
 * Settings | Tools | Terminal. Each project of a workspace gives the same values. A usual project has a workspace of one
 * project.
 */
@ApiStatus.Experimental
@ApiStatus.NonExtendable
interface TerminalWorkspaceOptionsProvider {
  /** The custom start directory that the user set, or `null` when it is default ([getDefaultStartingDirectory]) */
  val startingDirectory: Path?

  /** The shell command line that the user set, or `null` when it is default ([getDefaultShellCommandLine]) */
  suspend fun getShellCommandLine(): String?

  /**
   * Returns the shell command line that the user set for a Start directory in [eelDescriptor], or `null` when it is default.
   * Note, that returned command line require additional validation, because it may be incorrect
   * in the environment of the  requested [eelDescriptor].
   */
  @ApiStatus.Internal
  fun getShellCommandLine(eelDescriptor: EelDescriptor): String?

  /**
   * Sets the Start directory and the shell command line. `null` sets the default value.
   */
  suspend fun updateStartOptions(startingDirectory: Path?, shellCommandLine: String?)

  /**
   * The default value of the Start directory: the default value of the first project of the workspace, else the user home.
   * A plugin changes the default value of a project with
   * [org.jetbrains.plugins.terminal.startup.TerminalWorkingDirectoryCustomizer.getDefaultStartWorkingDirectory].
   */
  suspend fun getDefaultStartingDirectory(): Path

  /** The shell command line for the environment of the Start directory when the user set none. */
  suspend fun getDefaultShellCommandLine(): String

  companion object {
    @JvmStatic
    fun getInstance(workspace: Workspace): TerminalWorkspaceOptionsProvider = workspace.service<TerminalWorkspaceOptionsProviderImpl>()

    @JvmStatic
    fun getInstance(project: Project): TerminalWorkspaceOptionsProvider = getInstance(project.workspace)
  }
}

suspend fun TerminalWorkspaceOptionsProvider.getEffectiveShellCommandLine(): String {
  return getShellCommandLine() ?: getDefaultShellCommandLine()
}

/** [getEffectiveShellCommandLine] for a caller that cannot suspend. */
@RequiresBackgroundThread(generateAssertion = false)
@RequiresReadLockAbsence(generateAssertion = false)
fun TerminalWorkspaceOptionsProvider.getEffectiveShellCommandLineBlocking(): String {
  return runBlockingMaybeCancellable { getEffectiveShellCommandLine() }
}
