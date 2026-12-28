// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.backend

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.PyToolStatus
import com.intellij.python.pytools.backend.getCustomExecutablePath
import com.intellij.python.pytools.backend.statusOn
import com.jetbrains.python.errorProcessing.ExecError
import com.jetbrains.python.errorProcessing.ExecErrorReason
import com.jetbrains.python.errorProcessing.PyError
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.pathString
import kotlin.time.Duration.Companion.seconds

/** Why [tool] cannot be used on a machine, see [problemOn]. [message] is one line for the user. */
@ApiStatus.Internal
sealed interface PyToolProblem {
  val tool: PyTool
  val message: @Nls String

  /** The machine of [eelDescriptor] has no executable of [tool]. */
  class Missing internal constructor(
    override val tool: PyTool,
    override val message: @Nls String,
    val eelDescriptor: EelDescriptor,
    /** Whether an installation helps. It does not when the settings name another path, because that path has priority. */
    val canInstall: Boolean,
  ) : PyToolProblem

  /** The executable of [tool] is there and does not start. */
  class Broken internal constructor(override val tool: PyTool, override val message: @Nls String) : PyToolProblem
}

/**
 * The problem of this tool on the machine of [eelDescriptor], or `null` when it runs. The answer is also `null` when the
 * check takes longer than [STATUS_TIMEOUT], because a slow tool is not a broken one. [knownPath] is the executable to
 * check in place of the one that the machine has.
 */
@ApiStatus.Internal
suspend fun PyTool.problemOn(eelDescriptor: EelDescriptor, knownPath: Path? = null): PyToolProblem? {
  val name = packageName.name
  return when (val status = withTimeoutOrNull(STATUS_TIMEOUT) { statusOn(eelDescriptor, knownPath) }) {
    PyToolStatus.Missing -> {
      val customPath = getCustomExecutablePath(eelDescriptor)
      val message = when {
        customPath != null -> PySdkBundle.message("python.sdk.tool.custom.path.gone", name, customPath.pathString)
        eelDescriptor == LocalEelDescriptor -> PySdkBundle.message("python.sdk.tool.missing", name)
        else -> missingToolMessage(eelDescriptor.name)
      }
      PyToolProblem.Missing(this, message, eelDescriptor, canInstall = customPath == null)
    }
    is PyToolStatus.Broken -> PyToolProblem.Broken(this, PySdkBundle.message("python.sdk.tool.broken", name, status.error.shortReason()))
    is PyToolStatus.Works, is PyToolStatus.Unknown, null -> null
  }
}

/**
 * The problem of the tool that manages the environment of this interpreter, see [PythonInterpreter.ref], or `null`. The
 * pip manager stands for an environment that no tool manages, so it gives `null`. A target interpreter gives `null` too:
 * a check of a target starts a connection to it.
 */
@ApiStatus.Internal
suspend fun PythonInterpreter.toolProblem(): PyToolProblem? = when (this) {
  is NativePythonInterpreter ->
    if (ref.manager == PIP_MANAGER) null
    else ref.manager.tool()?.problemOn(pythonBinary.getEelDescriptor(), pythonEnvironment?.toolExecutable?.takeIf { it.exists() })
  is TargetPythonInterpreter -> null
}

/** Says that [machine] does not have this tool. */
@ApiStatus.Internal
fun PyTool.missingToolMessage(machine: String): @Nls String =
  PySdkBundle.message("python.sdk.tool.missing.on.machine", packageName.name, machine)

private val STATUS_TIMEOUT = 5.seconds

/** One line for a notification: the last line that the tool wrote, because a Python traceback ends with its cause. */
private fun PyError.shortReason(): @Nls String = when (val reason = (this as? ExecError)?.errorReason) {
  is ExecErrorReason.UnexpectedProcessTermination ->
    lastLine(reason.stderrString) ?: lastLine(reason.stdoutString) ?: PySdkBundle.message("python.sdk.tool.exit.code", reason.exitCode)
  is ExecErrorReason.CantStart -> reason.cantExecProcessError
  ExecErrorReason.Timeout, null -> message
}

private fun lastLine(output: String): String? = output.lineSequence().lastOrNull { it.isNotBlank() }?.trim()
