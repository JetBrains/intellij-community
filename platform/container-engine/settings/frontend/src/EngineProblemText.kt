// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveProblemDto
import org.jetbrains.annotations.Nls

/** Returns the localized text of [problem]. A failed CLI gives its exit code and the first line of its error output. */
internal fun problemText(problem: EngineProblemDto): @Nls String =
  when (problem) {
    is EngineProblemDto.Reason -> problem.text
    is EngineProblemDto.CliFailed -> failureText(problem.exitCode, problem.errorLine)
  }

private fun failureText(exitCode: Int?, line: String?): @Nls String =
  when {
    exitCode != null && line != null ->
      ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code.output", exitCode.toString(), line)
    exitCode != null -> ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code", exitCode.toString())
    line != null -> ContainerEngineSettingsBundle.message("problem.cli.failed.output", line)
    else -> ContainerEngineSettingsBundle.message("problem.cli.failed")
  }

/** Returns the localized text of a save that the store refused. */
internal fun saveProblemText(problem: EngineSaveProblemDto): @Nls String =
  when (problem) {
    is EngineSaveProblemDto.EnvironmentUnavailable ->
      ContainerEngineSettingsBundle.message("error.save.environment", problem.connectionName, problem.environmentName)
    is EngineSaveProblemDto.ConnectionMissing -> ContainerEngineSettingsBundle.message("error.save.missing", problem.connectionName)
    is EngineSaveProblemDto.DuplicateId -> ContainerEngineSettingsBundle.message("error.save.duplicate", problem.connectionName)
  }
