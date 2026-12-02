// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.smokeTests

import com.intellij.openapi.util.SystemInfo
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.jetbrains.env.debug.tasks.PyDebuggerTask
import com.jetbrains.env.pyTaskRunnerFixture
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test

@RequiresPyEnvConfiguration
@RunOnEnvironments(
  PredefinedPyEnvironments.VANILLA_2_7, PredefinedPyEnvironments.VENV_3_8_FULL, PredefinedPyEnvironments.VENV_3_9,
  PredefinedPyEnvironments.VENV_3_10, PredefinedPyEnvironments.VENV_3_11, PredefinedPyEnvironments.VENV_3_12_DJANGO,
  PredefinedPyEnvironments.VENV_3_13, PredefinedPyEnvironments.VENV_3_14,
)
class PythonDebuggerCythonSpeedupsTest {
  private val runner by pyTaskRunnerFixture()

  @Test
  fun `ensure speedups available`() {
    // Only needs to run on macOS and Windows, as we do not provide pre-built speedups for Linux
    Assumptions.assumeFalse(SystemInfo.isLinux, "No pre-built speedups for Linux")

    runner.run(object : PyDebuggerTask("/debug", "test2.py") {
      override fun testing() {
        waitForOutput(USING_CYTHON_SPEEDUPS_MESSAGE)
      }

      // Printing of the debug message happens on early stages when the debugger command line
      // is not parsed yet. Setting the environment variable forces the debug output print.
      override fun getEnvs() = mapOf("PYCHARM_DEBUG" to "True")
    })
  }

  companion object {
    const val USING_CYTHON_SPEEDUPS_MESSAGE = "Using Cython speedups"
  }
}
