@file:JvmName("ShShellDetection")

package com.intellij.sh.run

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.sh.ShBundle
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import kotlinx.coroutines.async
import org.jetbrains.annotations.ApiStatus
import kotlin.coroutines.cancellation.CancellationException

/**
 * Returns the executable of the default shell for the [project], without startup arguments.
 * A registered [ShDefaultShellPathProvider] gives the shell of the terminal for the environment of the project.
 * Else [detectDefaultShell] gives the login shell of that environment.
 */
@ApiStatus.Internal
suspend fun getDefaultShellPath(project: Project): EelPath {
  val eelDescriptor = if (project.isDefault) LocalEelDescriptor else project.getEelDescriptor()
  return project.serviceOrNull<ShDefaultShellPathProvider>()?.getDefaultShellPath(eelDescriptor) ?: eelDescriptor.detectDefaultShell()
}

/**
 * [getDefaultShellPath] for a caller that cannot suspend. The function shows modal progress on the EDT.
 * When the user cancels the progress, the function throws [com.intellij.openapi.progress.ProcessCanceledException].
 */
@ApiStatus.Internal
@RequiresBlockingContext
fun getDefaultShellPathBlocking(project: Project): EelPath {
  val title = ShBundle.message("sh.run.shell.default.progress")
  return runBlockingWithProgressOnEdt(project, title) { getDefaultShellPath(project) }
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
 * @return the shell executable in the spelling of this descriptor
 */
internal suspend fun EelDescriptor.detectDefaultShell(): EelPath = toEelApi().exec.getUserLoginShell()

/**
 * Resolves the [shellName], such as `bash`, to an executable in the environment of [eelDescriptor].
 * The shell of the terminal comes first when its executable has the [shellName].
 * The `PATH` of the environment gives the executable when the terminal has no such shell,
 * or when the executable of that shell is not executable.
 * The function shows modal progress on the EDT.
 *
 * @return the path of the executable in the spelling of the environment, or `null` when the environment has no such executable
 */
@ApiStatus.Internal
@RequiresBlockingContext
fun resolveShellExecutableBlocking(project: Project, eelDescriptor: EelDescriptor, shellName: String): String? {
  val title = ShBundle.message("sh.run.shell.resolve.progress", shellName)
  return runBlockingWithProgressOnEdt(project, title) { resolveShellExecutable(project, eelDescriptor, shellName) }
}

/**
 * Runs [action] and waits for its result. On the EDT, the wait shows modal progress with the [title], and the user can cancel it.
 * A cancel ends the wait at once and cancels [action]. A call to the file system that does not return cannot be cancelled,
 * so [action] runs in the scope of the [project], and the wait does not wait for its end.
 */
private fun <T> runBlockingWithProgressOnEdt(project: Project, title: @NlsContexts.DialogTitle String, action: suspend () -> T): T {
  val compute = ThrowableComputable<T, RuntimeException> {
    runBlockingMaybeCancellable {
      val result = ShRunFileScope.getInstance(project).coroutineScope.async { action() }
      try {
        result.await()
      }
      catch (e: CancellationException) {
        result.cancel()
        throw e
      }
    }
  }
  if (!ApplicationManager.getApplication().isDispatchThread) {
    return compute.compute()
  }
  return ProgressManager.getInstance().runProcessWithProgressSynchronously(compute, title, true, project)
}

private suspend fun resolveShellExecutable(project: Project, eelDescriptor: EelDescriptor, shellName: String): String? {
  val exec = eelDescriptor.toEelApi().exec
  val terminalShell = terminalShellExecutable(project, eelDescriptor, shellName)
  val terminalExecutable = terminalShell?.let { exec.findExeFilesInPath(it.toString()).firstOrNull() }
  return (terminalExecutable ?: exec.findExeFilesInPath(shellName).firstOrNull())?.toString()
}

/**
 * The executable of the shell of the terminal when its name is [shellName], without the startup arguments of the terminal.
 * The [ShDefaultShellPathProvider] gives it.
 */
private suspend fun terminalShellExecutable(project: Project, eelDescriptor: EelDescriptor, shellName: String): EelPath? {
  val executable = project.serviceOrNull<ShDefaultShellPathProvider>()?.getDefaultShellPath(eelDescriptor) ?: return null
  val executableName = FileUtilRt.getNameWithoutExtension(executable.fileName)
  return executable.takeIf { executableName.equals(shellName, ignoreCase = true) }
}
