// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env

import com.intellij.execution.processTools.getBareExecutionResult
import com.intellij.execution.target.TargetEnvironmentRequest
import com.intellij.execution.target.TargetProgressIndicator
import com.intellij.execution.target.TargetedCommandLineBuilder
import com.jetbrains.python.PYTHON_VERSION_ARG
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor
import org.junit.jupiter.api.Assertions


suspend fun getPythonVersion(commandLineBuilder: TargetedCommandLineBuilder,
                                      flavor: PythonSdkFlavor<*>,
                                      request: TargetEnvironmentRequest): String? {
  commandLineBuilder.addParameter(PYTHON_VERSION_ARG)
  val commandLine = commandLineBuilder.build()
  val result = request
    .prepareEnvironment(TargetProgressIndicator.EMPTY)
    .createProcess(commandLine).getBareExecutionResult()

  // Conda python may send version to stderr, check both

  val err = result.stdErr.decodeToString()
  val out = result.stdOut.decodeToString()
  Assertions.assertEquals(0, result.exitCode, err)
  val versionString = out.ifBlank { err }.trim()
  return PythonSdkFlavor.getVersionStringFromOutput(versionString)
}
