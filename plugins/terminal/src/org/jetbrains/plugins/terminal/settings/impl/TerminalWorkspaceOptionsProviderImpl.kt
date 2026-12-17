// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.settings.impl

// @spec community/plugins/terminal/openspec/specs/settings/spec.md

import com.intellij.execution.wsl.WslPath
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.workspace.Workspace
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelResult.Error
import com.intellij.platform.eel.EelResult.Ok
import com.intellij.platform.eel.fs.EelFileInfo
import com.intellij.platform.eel.fs.stat
import com.intellij.platform.eel.isMac
import com.intellij.platform.eel.isWindows
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.util.text.nullize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.fetchMinimalEnvironmentVariables
import org.jetbrains.plugins.terminal.findProjectDefaultStartingDirectory
import org.jetbrains.plugins.terminal.getUserHomePath
import org.jetbrains.plugins.terminal.settings.TerminalLocalOptions
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.shouldUseEelApi
import java.nio.file.Files
import java.nio.file.Path

/**
 * The rules of [TerminalWorkspaceOptionsProvider]. [TerminalWorkspaceOptionsStorage] keeps the values of the workspace,
 * and [TerminalLocalOptions] keeps the shell command line of a local Start directory.
 * The primary project of the workspace is the first project of [Workspace.projects].
 * See decision 2026-12-15-ijpl-263507-the-workspace-keeps-the-start-options, D2 and D3.
 */
@ApiStatus.Internal
@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
class TerminalWorkspaceOptionsProviderImpl(private val workspace: Workspace) : TerminalWorkspaceOptionsProvider {
  private val storage: TerminalWorkspaceOptionsStorage
    get() = TerminalWorkspaceOptionsStorage.getInstance(workspace)

  private val primaryProject: Project?
    get() = workspace.projects.firstOrNull()

  override val startingDirectory: Path?
    get() = storage.state.startingDirectory.nullize(nullizeSpaces = true)?.let { NioFiles.toPath(it) }

  override suspend fun getShellCommandLine(): String? {
    return getShellCommandLine((startingDirectory ?: getDefaultStartingDirectory()).getEelDescriptor())
  }

  override fun getShellCommandLine(eelDescriptor: EelDescriptor): String? {
    val shellCommandLine = if (eelDescriptor == LocalEelDescriptor) {
      TerminalLocalOptions.getInstance().shellPath
    }
    else {
      storage.state.shellCommandLine.takeIf { isStoreTrusted() }
    }
    return shellCommandLine.nullize(nullizeSpaces = true)
  }

  override suspend fun updateStartOptions(startingDirectory: Path?, shellCommandLine: String?) {
    val shellCommandLineToStore = shellCommandLine.nullize(nullizeSpaces = true)
    val isLocal = isLocal(startingDirectory ?: getDefaultStartingDirectory())
    storage.update { state ->
      state.copy(startingDirectory = startingDirectory?.toString(),
                 shellCommandLine = if (isLocal) state.shellCommandLine else shellCommandLineToStore)
    }
    if (isLocal) {
      TerminalLocalOptions.getInstance().shellPath = shellCommandLineToStore
    }
  }

  /** An empty workspace has no environment of its own, so it takes the local user home. */
  override suspend fun getDefaultStartingDirectory(): Path {
    val primaryProject = primaryProject
    val projectDefault = primaryProject?.let { withContext(Dispatchers.IO) { findProjectDefaultStartingDirectory(it) } }
    return projectDefault ?: getUserHomePath(primaryProject?.getEelDescriptor() ?: LocalEelDescriptor)
  }

  override suspend fun getDefaultShellCommandLine(): String {
    val startingDirectory = startingDirectory ?: getDefaultStartingDirectory()
    if (shouldUseEelApi()) {
      return findDefaultShellCommandLine(startingDirectory.getEelDescriptor())
    }
    if (SystemInfo.isWindows) {
      val wslDistributionName = WslPath.parseWindowsUncPath(startingDirectory.toString())?.distributionId
      if (wslDistributionName != null) {
        return "wsl.exe --distribution $wslDistributionName"
      }
    }
    return withContext(Dispatchers.IO) { findLocalShellPath() }
  }

  /**
   * A shell command line of an untrusted project must not start a process (IDEA-283824). In a workspace of one project,
   * the folder of that project holds the store. A JetBrains Light workspace keeps its store in a folder of the IDE, and
   * its members are trusted. See decision 2026-12-15-ijpl-263507-the-workspace-keeps-the-start-options, D4.
   */
  private fun isStoreTrusted(): Boolean = workspace.projects.all { TrustedProjects.isProjectTrusted(it) }
}

private fun isLocal(directory: Path): Boolean = directory.getEelDescriptor() === LocalEelDescriptor

private fun findLocalShellPath(): String {
  val shell = System.getenv("SHELL")?.let { NioFiles.toPath(it) }
  if (shell != null && Files.exists(shell)) {
    return shell.toString()
  }
  if (SystemInfo.isUnix) {
    val bashPath = NioFiles.toPath("/bin/bash")
    if (bashPath != null && Files.exists(bashPath)) {
      return bashPath.toString()
    }
    return "/bin/sh"
  }
  return "powershell.exe"
}

/**
 * The default shell of the terminal in [eelDescriptor], in its spelling: `powershell.exe` in Windows. Elsewhere, the first
 * regular file of `SHELL` in the minimal environment, `/bin/zsh` in macOS and `/bin/bash`, else `/bin/sh`.
 */
@ApiStatus.Internal
suspend fun findDefaultShellCommandLine(eelDescriptor: EelDescriptor): String {
  if (eelDescriptor.osFamily.isWindows) {
    return "powershell.exe"
  }
  val eelApi = eelDescriptor.toEelApi()
  val envs = eelApi.fetchMinimalEnvironmentVariables()
  val candidates = listOfNotNull(
    envs["SHELL"],
    "/bin/zsh".takeIf { eelApi.platform.isMac },
    "/bin/bash"
  ).distinct()
  return candidates.firstOrNull { isFile(it, eelApi) } ?: "/bin/sh"
}

/** Whether [absoluteFilePath] is a regular file. It follows the symlinks, as `Files.isRegularFile`. */
private suspend fun isFile(absoluteFilePath: String, eelApi: EelApi): Boolean {
  val path = try {
    EelPath.parse(absoluteFilePath, eelApi.descriptor)
  }
  catch (_: EelPathException) {
    return false
  }
  return when (val result = eelApi.fs.stat(path).resolveAndFollow().eelIt()) {
    is Ok -> result.value.type is EelFileInfo.Type.Regular
    is Error -> false
  }
}
