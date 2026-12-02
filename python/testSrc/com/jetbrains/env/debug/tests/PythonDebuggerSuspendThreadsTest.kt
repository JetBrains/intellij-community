// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.tests

import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.jetbrains.env.debug.tasks.PyDebuggerTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.python.debugger.PyThreadInfo
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.run.AbstractPythonRunConfiguration
import com.jetbrains.python.run.PythonRunConfiguration
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

@RequiresPyEnvConfiguration
@RunOnEnvironments(
  PredefinedPyEnvironments.VANILLA_2_7, PredefinedPyEnvironments.VENV_3_8_FULL, PredefinedPyEnvironments.VENV_3_9,
  PredefinedPyEnvironments.VENV_3_10, PredefinedPyEnvironments.VENV_3_11, PredefinedPyEnvironments.VENV_3_12_DJANGO,
  PredefinedPyEnvironments.VENV_3_13, PredefinedPyEnvironments.VENV_3_14,
)
class PythonDebuggerSuspendThreadsTest {
  private val runner by pyTaskRunnerFixture()

  @Test
  fun testSuspendAllThreadsPolicy() {
    runner.run(object : PyDebuggerTask("/debug", "test_two_threads.py") {

      override fun before() {
        toggleBreakpoint(getFilePath(scriptName), 17)
        setBreakpointSuspendPolicy(project, 17, SuspendPolicy.ALL)
        setWaitForTermination(false)
      }

      @Throws(Exception::class)
      override fun testing() {
        waitForAllThreadsPause()
        eval("m").hasValue("42")
        Assertions.assertNull(runningThread)
        resume()
      }

      override fun isLanguageLevelSupported(level: LanguageLevel): Boolean {
        return level > LanguageLevel.PYTHON38
      }
    })
  }

  @Test
  fun testSuspendAllThreadsResume() {
    runner.run(object : PyDebuggerTask("/debug", "test_two_threads_resume.py") {
      override fun createRunConfiguration(sdkHome: String, interpreter: PythonInterpreter?): AbstractPythonRunConfiguration<*> {
        val runConfiguration = super.createRunConfiguration(sdkHome, interpreter) as PythonRunConfiguration
        runConfiguration.envs["PYDEVD_USE_CYTHON"] = "NO"
        return runConfiguration
      }


      override fun before() {
        toggleBreakpoint(getFilePath(scriptName), 10)
        setBreakpointSuspendPolicy(project, 10, SuspendPolicy.ALL)
        setWaitForTermination(false)
      }

      @Throws(Exception::class)
      override fun testing() {
        waitForPause()
        eval("x").hasValue("12")
        resume()
        waitForPause()
        eval("x").hasValue("12")
        resume()
      }

      override fun isLanguageLevelSupported(level: LanguageLevel): Boolean {
        return level > LanguageLevel.PYTHON38
      }
    })
  }

  @Test
  fun testSuspendOneThreadPolicy() {
    runner.run(object : PyDebuggerTask("/debug", "test_two_threads.py") {
      override fun before() {
        toggleBreakpoint(getFilePath(scriptName), 17)
        setBreakpointSuspendPolicy(project, 17, SuspendPolicy.THREAD)
        setWaitForTermination(false)
      }

      @Throws(Exception::class)
      override fun testing() {
        waitForPause()
        eval("m").hasValue("42")
        val runningThread = myDebugProcess.threads.stream().filter { thread: PyThreadInfo -> "Thread1" == thread.name }.findFirst()
        Assertions.assertNotNull(runningThread)
        setProcessCanTerminate(true)
        disposeDebugProcess()
      }

      override fun isLanguageLevelSupported(level: LanguageLevel): Boolean {
        return level > LanguageLevel.PYTHON38
      }
    })
  }
}