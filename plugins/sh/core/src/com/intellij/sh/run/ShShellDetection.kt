@file:JvmName("ShShellDetection")

package com.intellij.sh.run

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.toEelApiBlocking
import com.intellij.sh.ShBundle
import com.intellij.util.PathUtil
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Files
import java.nio.file.Path

/**
 * Returns the path to the default shell for the [project].
 * A registered [ShDefaultShellPathProvider] gives the path for a local project.
 * For other projects, the path comes from [detectDefaultShell].
 */
@ApiStatus.Internal
fun getDefaultShell(project: Project): String {
  val shellPathProvider = project.getService(ShDefaultShellPathProvider::class.java)
  val eelDescriptor = if (project.isDefault) LocalEelDescriptor else project.getEelDescriptor()

  if (shellPathProvider != null && eelDescriptor == LocalEelDescriptor) { // todo: remove this check when terminal will be migrated to eel
    @Suppress("DEPRECATION")
    return shellPathProvider.defaultShell
  }
  return eelDescriptor.detectDefaultShell().toString()
}

/**
 * Resolves the user's default login shell on the [EelDescriptor]'s target (local, WSL or Docker) by reading the system passwd database
 * (`getent passwd <uid>` / `/etc/passwd`) via [com.intellij.platform.eel.EelExecApi.getUserLoginShell].
 *
 * It deliberately does **not** spawn a login shell or fetch login-shell environment variables (e.g. via `fetchLoginShellEnvVariables`).
 * Spawning a login shell executes the user's startup scripts (`.bashrc`/`.profile`), which can block for an unbounded time.
 * F.e. on IJPL-229839 a slow `.bashrc` inside an environment blocked the background action update for the Project View context
 * menu, so the menu was never built and only a spinner was shown.
 * A passwd lookup is bounded and free from side effects.
 *
 * @return the nio [Path] to the shell executable on the host, mapped for this descriptor via [asNioPath].
 */
internal fun EelDescriptor.detectDefaultShell(): Path =
  runBlockingMaybeCancellable {
    toEelApiBlocking().exec.getUserLoginShell()
  }.asNioPath()

/**
 * Resolves the [shellName], such as `bash`, to an executable in the environment of [eelDescriptor].
 * The shell of the terminal settings comes first when its executable has the [shellName] and runs in a local environment.
 * The `PATH` of the environment gives the executable when the terminal settings have no such shell,
 * or when the executable of that shell does not exist or is not executable.
 * The function shows modal progress on the EDT.
 *
 * @return the path of the executable in the spelling of the environment, or `null` when the environment has no such executable
 */
@ApiStatus.Internal
@RequiresBlockingContext
fun resolveShellExecutableBlocking(project: Project, eelDescriptor: EelDescriptor, shellName: String): String? {
  val resolve = ThrowableComputable<String?, RuntimeException> {
    runBlockingMaybeCancellable { resolveShellExecutable(project, eelDescriptor, shellName) }
  }
  if (!ApplicationManager.getApplication().isDispatchThread) {
    return resolve.compute()
  }
  return ProgressManager.getInstance().runProcessWithProgressSynchronously(
    resolve, ShBundle.message("sh.run.shell.resolve.progress", shellName), true, project)
}

private suspend fun resolveShellExecutable(project: Project, eelDescriptor: EelDescriptor, shellName: String): String? {
  val exec = eelDescriptor.toEelApi().exec
  val terminalShell = terminalShellExecutable(project, eelDescriptor, shellName)
  val terminalExecutable = terminalShell?.let { exec.findExeFilesInPath(it).firstOrNull() }
  return (terminalExecutable ?: exec.findExeFilesInPath(shellName).firstOrNull())?.toString()
}

/**
 * The executable of the shell of the terminal settings when its name is [shellName], without the startup arguments of the terminal.
 * The terminal settings give a host path, so the function returns `null` for an environment that is not local.
 */
@OptIn(LowLevelLocalMachineAccess::class)
private fun terminalShellExecutable(project: Project, eelDescriptor: EelDescriptor, shellName: String): String? {
  if (eelDescriptor != LocalEelDescriptor) return null
  val shellPathProvider = project.getService(ShDefaultShellPathProvider::class.java) ?: return null
  @Suppress("DEPRECATION")
  val shellPath = shellPathProvider.defaultShell
  val executable = if (isExistingAbsoluteFile(shellPath)) shellPath
                   else ParametersListUtil.parse(shellPath, false, OS.CURRENT != OS.Windows).firstOrNull() ?: return null
  val executableName = FileUtilRt.getNameWithoutExtension(PathUtil.getFileName(executable))
  return executable.takeIf { executableName.equals(shellName, ignoreCase = true) }
}

private fun isExistingAbsoluteFile(path: String): Boolean {
  val file = NioFiles.toPath(path)
  return file != null && file.isAbsolute && Files.isRegularFile(file)
}
