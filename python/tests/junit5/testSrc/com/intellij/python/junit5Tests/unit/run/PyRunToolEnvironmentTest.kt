// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.run

import com.intellij.execution.target.local.LocalTargetEnvironment
import com.intellij.execution.target.local.LocalTargetEnvironmentRequest
import com.intellij.execution.target.value.TargetValue
import com.intellij.execution.target.value.constant
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.run.PythonScriptExecution
import com.jetbrains.python.run.buildTargetedCommandLine
import com.jetbrains.python.run.features.PyRunToolParameters
import com.jetbrains.python.sdk.add.v2.PathHolder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The activation of an environment does not replace a variable of the run tool. The activate script of an environment
 * holds the absolute path where the environment was made, such as the path of the original project after a copy. uv
 * then warns that `VIRTUAL_ENV` names another environment (PY-94643).
 */
@TestApplication
@Subsystems.Run
@Layers.Functional
internal class PyRunToolEnvironmentTest {
  @Test
  fun `a variable of the run tool wins over the activation`(@TempDir dir: Path) {
    val execution = PythonScriptExecution().apply { pythonScriptPath = constant("main.py") }
    val runTool = PyRunToolParameters(PathHolder.Eel(dir.resolve("uv")), listOf("run"), mapOf("VIRTUAL_ENV" to "copy-venv"))

    val commandLine = execution.buildTargetedCommandLine(
      targetEnvironment = LocalTargetEnvironment(LocalTargetEnvironmentRequest()),
      interpreterParameters = emptyList(),
      isUsePty = false,
      runTool = runTool,
      configurePython = { it.exePath = TargetValue.fixed(dir.resolve("python").toString()) },
      userPaths = emptyList(),
      activateEnvironment = { it["VIRTUAL_ENV"] = "original-venv"; it["ACTIVATED"] = "yes" },
    )

    assertThat(commandLine.environmentVariables).containsEntry("VIRTUAL_ENV", "copy-venv").containsEntry("ACTIVATED", "yes")
  }
}
