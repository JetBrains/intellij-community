// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("ShBatchFile")

package com.intellij.sh.run

import com.intellij.execution.ExecutionException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.psi.PsiFile
import com.intellij.sh.ShBundle
import com.intellij.util.PathUtilRt
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

/**
 * Runs the specified command and terminates the command interpreter.
 */
@ApiStatus.Internal
const val CMD_OPTIONS: String = "/c"

/**
 * Returns whether [file] is a Windows batch file that the IDE can run. See [isWindowsBatchFile] with a project.
 */
@ApiStatus.Internal
fun isWindowsBatchFile(file: PsiFile): Boolean =
  isWindowsBatchFile(file.project, file.virtualFile)

/**
 * Returns whether [file] is a Windows batch file that the IDE can run.
 * The IDE host must run Windows, and the run environment of [file] must be Windows.
 * The run environment is the environment of [file]. For a local file, it is the environment of [project].
 * So a batch file in WSL, or a local batch file in a WSL project, is not a Windows batch file here.
 * The function reads only the descriptor of the environment, so it does not start the environment.
 */
@ApiStatus.Internal
@OptIn(LowLevelLocalMachineAccess::class)
fun isWindowsBatchFile(project: Project, file: VirtualFile?): Boolean =
  OS.CURRENT == OS.Windows && file != null && isBatchFileName(file.name) && isWindows(runEnvironment(project, file))

private fun runEnvironment(project: Project, file: VirtualFile): EelDescriptor {
  val fileEnvironment = file.toNioPathOrNull()?.getEelDescriptor()
  return if (fileEnvironment == null || fileEnvironment == LocalEelDescriptor) project.getEelDescriptor() else fileEnvironment
}

private fun isWindows(environment: EelDescriptor): Boolean =
  when (environment.osFamily) {
    EelOsFamily.Windows -> true
    EelOsFamily.Posix -> false
  }

/**
 * Returns whether cmd would run the batch file [scriptPath] in [environment], which is not Windows.
 * cmd is an [interpreterPath] of `cmd` or `cmd.exe`. Another interpreter gets no check.
 * An empty [interpreterPath] gets no check either, because outside Windows the script runs by itself, such as a polyglot `bazel.cmd`.
 */
@ApiStatus.Internal
fun isBatchRunOutsideWindows(interpreterPath: String, scriptPath: String, environment: EelDescriptor): Boolean =
  isBatchFileName(scriptPath) && isCmdExecutable(interpreterPath) && !isWindows(environment)

/**
 * Returns whether a batch file with the interpreter [interpreterPath] runs with cmd: the path is empty, `cmd`, or `cmd.exe`.
 */
@ApiStatus.Internal
fun isCmdInterpreter(interpreterPath: String): Boolean =
  interpreterPath.isBlank() || isCmdExecutable(interpreterPath)

/**
 * Returns whether cmd would run the batch file [scriptPath] in [environment] from a working directory that cmd does not support.
 * See [checkCmdWorkingDirectory]. cmd is an empty [interpreterPath], `cmd`, or `cmd.exe`.
 * Outside Windows the function returns `false`, so [isBatchRunOutsideWindows] reports the environment first.
 */
@ApiStatus.Internal
fun isBatchRunInUnsupportedWorkingDirectory(
  interpreterPath: String,
  scriptPath: String,
  workingDirectory: String,
  environment: EelDescriptor,
): Boolean =
  isBatchFileName(scriptPath) && isCmdInterpreter(interpreterPath) && isWindows(environment) && isUncPath(workingDirectory)

/**
 * Throws [ExecutionException] when [workingDirectory] starts with two separators, such as the UNC path `\\server\share\dir`.
 * cmd does not support such a working directory: it prints a warning, runs the command in the Windows directory,
 * and keeps the exit code of the batch file. The forms `\\?\UNC\server\share` and `\\?\C:\dir` start with two separators too.
 * A UNC script path runs with a working directory on a drive, so the script path gets no check.
 */
@ApiStatus.Internal
@Throws(ExecutionException::class)
fun checkCmdWorkingDirectory(workingDirectory: String) {
  if (isUncPath(workingDirectory)) throw ExecutionException(ShBundle.message("sh.run.batch.unc.working.directory"))
}

private fun isUncPath(path: String): Boolean =
  PathUtilRt.startsWithSeparatorSeparator(path.trim())

/**
 * Checks for a Windows batch file extension regardless of the host OS.
 */
@ApiStatus.Internal
fun isBatchFileName(fileName: String): Boolean =
  fileName.endsWith(".bat", ignoreCase = true) ||
  fileName.endsWith(".cmd", ignoreCase = true)

/**
 * Returns the Windows command interpreter: ComSpec, or `cmd.exe` in the `System32` directory of SystemRoot when ComSpec is not configured.
 */
@ApiStatus.Internal
fun cmdInterpreter(): String =
  cmdInterpreter(System.getenv("ComSpec"), System.getenv("SystemRoot"))

/**
 * Returns [comSpec] without its leading and trailing whitespace.
 * When [comSpec] is `null`, empty, or only whitespace, returns `cmd.exe` in the `System32` directory of [systemRoot], or of `C:\Windows`.
 * The path is absolute, because for a bare name Windows searches the directory of the IDE and its current directory before `System32`.
 */
@ApiStatus.Internal
@VisibleForTesting
fun cmdInterpreter(comSpec: String?, systemRoot: String?): String =
  comSpec.trimToNull() ?: "${systemRoot.trimToNull()?.trimEnd('\\', '/') ?: "C:\\Windows"}\\System32\\cmd.exe"

private fun String?.trimToNull(): String? =
  this?.trim()?.takeUnless { it.isEmpty() }

/**
 * The process that runs the batch file [scriptPath]: the executable first, then its arguments.
 * The terminal and the Run tool window start this process without a shell.
 *
 * An empty [interpreterPath] gives [cmdInterpreter] with `/c`, and [interpreterOptions] do not count.
 * The script path gets backslashes, because a configuration stores it with slashes.
 * [interpreterOptions] and [scriptOptions] are split as for a `.sh` file, see [ParametersListUtil.parse].
 *
 * For cmd, the word `call` stands before the script path: `cmd.exe /c call <script> <arguments>`.
 * Without it, `cmd /c` removes the first and the last quote of its command when the command has more than two quotes,
 * so a script path with a space and a quoted argument does not run.
 * The IDE adds no quotes and no escapes for cmd and checks no character. The process start quotes an argument
 * with a space or a tab as for any Windows program, and cmd reads the resulting command line by its own rules:
 * special characters, `%` and `!` expansion, quotes, and command operators.
 * Another interpreter gets the script path and the script options without `call`.
 */
@ApiStatus.Internal
fun batchProcessCommand(interpreterPath: String, interpreterOptions: String, scriptPath: String, scriptOptions: String): List<String> {
  if (interpreterPath.isBlank()) return batchProcessCommand(cmdInterpreter(), CMD_OPTIONS, scriptPath, scriptOptions)
  return buildList {
    add(interpreterPath)
    addAll(ParametersListUtil.parse(interpreterOptions))
    if (isCmdExecutable(interpreterPath)) add("call")
    add(scriptPath.replace('/', '\\'))
    addAll(ParametersListUtil.parse(scriptOptions))
  }
}

private fun isCmdExecutable(path: String): Boolean {
  val name = path.trim().substringAfterLast('\\').substringAfterLast('/')
  return name.equals("cmd", ignoreCase = true) || name.equals("cmd.exe", ignoreCase = true)
}
