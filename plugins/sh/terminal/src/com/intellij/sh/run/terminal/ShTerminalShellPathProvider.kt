// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run.terminal

import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelExecPosixApi
import com.intellij.platform.eel.EelExecWindowsApi
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.environmentVariables
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.sh.run.ShDefaultShellPathProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.runner.LocalTerminalStartCommandBuilder
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.settings.impl.findDefaultShellCommandLine

/**
 * Gives the shell of the terminal settings when it exists in the requested environment. Else it gives the default shell of
 * the terminal for that environment. So a shell of another environment, such as `powershell.exe` in a WSL project, does not apply.
 * A command name becomes the absolute path that the `PATH` of the environment gives.
 */
internal class ShTerminalShellPathProvider(private val project: Project) : ShDefaultShellPathProvider {
  override suspend fun getDefaultShellPath(eelDescriptor: EelDescriptor): EelPath? {
    val eelApi = eelDescriptor.toEelApi()
    val shellCommandLine = TerminalWorkspaceOptionsProvider.getInstance(project).getShellCommandLine(eelDescriptor)
    val executable = shellCommandLine?.let {
      // The split checks if a path with spaces is a file.
      withContext(Dispatchers.IO) { LocalTerminalStartCommandBuilder.convertShellPathToCommand(it, eelDescriptor).firstOrNull() }
    }
    val terminalShell = executable?.let { findExecutable(it, eelApi) }
    if (terminalShell != null) return terminalShell
    val defaultShell = findDefaultShellCommandLine(eelDescriptor)
    return EelPath.parseOrNull(defaultShell, eelDescriptor) ?: findOnPath(defaultShell, eelApi)
  }
}

/**
 * The file of [executable] in the environment of [eelApi], or `null` when the environment has no such file.
 * An absolute path must be an executable file, see [findExecutableFile]. A command name must be on the `PATH`, see [findOnPath].
 * A relative path has no file. A Windows program has no file in a POSIX environment, also when WSL puts the Windows `PATH` on its `PATH`.
 */
private suspend fun findExecutable(executable: String, eelApi: EelApi): EelPath? {
  if (isWindowsProgramProhibited(executable, eelApi.descriptor.osFamily)) return null
  val path = EelPath.parseOrNull(executable, eelApi.descriptor)
  return when {
    path != null -> findExecutableFile(path, eelApi.exec)
    isCommandName(executable) -> findOnPath(executable, eelApi)
    else -> null
  }
}

/**
 * Finds the command [name] on the `PATH` of the environment of [eelApi]. A non-local POSIX environment gives the `PATH` of
 * its minimal environment, as for the default shell of the terminal. There, [EelExecApi.findExeFilesInPath] can start a login
 * shell, and the startup files of the user can block it for a long time.
 */
private suspend fun findOnPath(name: String, eelApi: EelApi): EelPath? {
  val exec = eelApi.exec
  if (eelApi.descriptor == LocalEelDescriptor) return exec.findExeFilesInPath(name).firstOrNull()
  return when (exec) {
    is EelExecPosixApi -> minimalPathDirectories(exec).firstNotNullOfOrNull { findExecutableFile(it.getChild(name), exec) }
    is EelExecWindowsApi -> exec.findExeFilesInPath(name).firstOrNull()
  }
}

private suspend fun minimalPathDirectories(exec: EelExecPosixApi): List<EelPath> {
  val environment = try {
    exec.environmentVariables().minimal().eelIt().await()
  }
  catch (_: EelExecApi.EnvironmentVariablesException) {
    emptyMap()
  }
  return environment["PATH"].orEmpty().split(':').mapNotNull { EelPath.parseOrNull(it, exec.descriptor) }
}

/**
 * The file that the environment starts for the absolute [path], or `null` when it has no such executable file.
 * [EelExecApi.findExeFilesInPath] checks only the directory of an absolute path. A local Windows environment also accepts
 * an App Execution Alias, such as `pwsh.exe` of the Microsoft Store, which is not a regular file for Java.
 */
private suspend fun findExecutableFile(path: EelPath, exec: EelExecApi): EelPath? = exec.findExeFilesInPath(path.toString()).firstOrNull()

private fun isWindowsProgramProhibited(executable: String, osFamily: EelOsFamily): Boolean {
  return when (osFamily) {
    EelOsFamily.Posix -> executable.endsWith(".exe", ignoreCase = true)
    EelOsFamily.Windows -> false
  }
}

private fun isCommandName(executable: String): Boolean = executable.none { it == '/' || it == '\\' }
