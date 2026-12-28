// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.configuration

import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.PyToolStatus
import com.intellij.python.pytools.backend.statusOn
import com.intellij.python.sdk.backend.PIP_MANAGER
import com.intellij.python.sdk.backend.PySdkBundle
import com.jetbrains.python.errorProcessing.ExecError
import com.jetbrains.python.errorProcessing.ExecErrorReason
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.eelDescriptor
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import kotlin.time.Duration.Companion.seconds

/**
 * This offer, or [CreateInterpreterInfo.BrokenTool] when it needs [tool] to make an environment and [tool] does not start
 * on the machine of [pyProject]. Any other offer stays: an existing environment works without its tool. The offer also
 * stays when the check takes longer than [STATUS_TIMEOUT], because a slow tool is not a broken one.
 */
@ApiStatus.Internal
suspend fun CreateInterpreterInfo.orBrokenTool(pyProject: PyProject, tool: PyTool): CreateInterpreterInfo {
  // The pip manager stands for an environment that no tool manages.
  if (this !is CreateInterpreterInfo.WillCreateEnv || tool.fusId == PIP_MANAGER) return this
  val status = withTimeoutOrNull(STATUS_TIMEOUT) { tool.statusOn(pyProject.eelDescriptor) }
  return if (status is PyToolStatus.Broken) {
    CreateInterpreterInfo.BrokenTool(tool, PySdkBundle.message("python.sdk.tool.broken", tool.packageName.name, status.error.shortReason()))
  }
  else this
}

private val STATUS_TIMEOUT = 5.seconds

/** One line for a notification: the last line that the tool wrote, because a Python traceback ends with its cause. */
private fun PyError.shortReason(): @Nls String = when (val reason = (this as? ExecError)?.errorReason) {
  is ExecErrorReason.UnexpectedProcessTermination ->
    lastLine(reason.stderrString) ?: lastLine(reason.stdoutString) ?: PySdkBundle.message("python.sdk.tool.exit.code", reason.exitCode)
  is ExecErrorReason.CantStart -> reason.cantExecProcessError
  ExecErrorReason.Timeout, null -> message
}

private fun lastLine(output: String): String? = output.lineSequence().lastOrNull { it.isNotBlank() }?.trim()
