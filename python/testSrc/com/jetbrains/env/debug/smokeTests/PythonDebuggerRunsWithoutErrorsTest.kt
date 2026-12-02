// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.smokeTests

import com.intellij.openapi.application.ApplicationManager
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.testFramework.assertions.Assertions
import com.jetbrains.env.debug.tasks.PyDebuggerTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.python.debugger.PyDebugRunner
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@RequiresPyEnvConfiguration
@RunOnEnvironments(
  PredefinedPyEnvironments.VANILLA_2_7, PredefinedPyEnvironments.VENV_3_8_FULL, PredefinedPyEnvironments.VENV_3_9,
  PredefinedPyEnvironments.VENV_3_10, PredefinedPyEnvironments.VENV_3_11, PredefinedPyEnvironments.VENV_3_12_DJANGO,
  PredefinedPyEnvironments.VENV_3_13, PredefinedPyEnvironments.VENV_3_14,
)
class PythonDebuggerRunsWithoutErrorsTest {
  private val runner by pyTaskRunnerFixture()

  private var originalDisableDebuggerTracing: Boolean? = null

  @BeforeEach
  fun disableDebuggerTracing() {
    val application = ApplicationManager.getApplication()
    originalDisableDebuggerTracing = application.getUserData(FORCE_DISABLE_DEBUGGER_TRACING)
    application.putUserData(FORCE_DISABLE_DEBUGGER_TRACING, true)
  }

  @AfterEach
  fun restoreDebuggerTracing() {
    ApplicationManager.getApplication().putUserData(FORCE_DISABLE_DEBUGGER_TRACING, originalDisableDebuggerTracing)
  }

  @Test
  fun `ensure no error messages in output`() {
    runner.run(object : PyDebuggerTask("debug", "test2.py") {
      init {
        setProcessCanTerminate(true)
      }

      override fun before() {
        // It's essential to stop at a breakpoint. Otherwise, the debugger process
        // can finish before it is fully initialized. `KeyboardInterrupt` may be raised
        // and not caught in such a case.
        toggleBreakpoint(6)
      }

      override fun testing() {
        waitForPause()
        resume()
        if (stderr().isNotEmpty()) {
          Assertions.fail<Unit>("The debugger output contains error messages.")
        }
      }
    })
  }

  private companion object {
    private val FORCE_DISABLE_DEBUGGER_TRACING = PyDebugRunner.FORCE_DISABLE_DEBUGGER_TRACING
  }
}