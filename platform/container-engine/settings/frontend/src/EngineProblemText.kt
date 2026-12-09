// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.platform.containerEngine.settings.shared.EngineCallDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import org.jetbrains.annotations.Nls

/** Returns the cause sentence of [problem]. The status line shows it. */
internal fun problemTitle(problem: EngineProblemDto): @Nls String =
  when (problem) {
    is EngineProblemDto.Reason -> problem.text
  }

/**
 * Returns the detail lines of [problem]: the command, the exit code, and the lines of the output.
 * The list is empty when the problem has no details. The page shows no Details link then.
 */
internal fun problemDetails(problem: EngineProblemDto): List<@Nls String> =
  when (problem) {
    is EngineProblemDto.Reason -> buildList {
      problem.call?.let { addAll(callLines(it)) }
      addAll(problem.outputLines)
    }
  }

private fun callLines(call: EngineCallDto): List<@Nls String> = buildList {
  if (call.commandLine.isNotBlank()) add(ContainerEngineSettingsBundle.message("problem.call.command", call.commandLine))
  val exitCode = call.exitCode
  add(
    if (exitCode != null) ContainerEngineSettingsBundle.message("problem.call.exit.code", exitCode.toString())
    else when (call.noExitCode) {
      EngineCallDto.NoExitCode.NOT_STARTED -> ContainerEngineSettingsBundle.message("problem.call.not.started")
      EngineCallDto.NoExitCode.TIMED_OUT -> ContainerEngineSettingsBundle.message("problem.call.timed.out")
      EngineCallDto.NoExitCode.UNKNOWN -> ContainerEngineSettingsBundle.message("problem.call.no.exit.code")
    }
  )
}
