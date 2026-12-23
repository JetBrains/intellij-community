/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.env.python.testing

import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.jetbrains.env.ut.PyScriptTestProcessRunner
import com.jetbrains.python.testing.PyTrialTestConfiguration
import com.jetbrains.python.testing.PyTrialTestFactory
import com.jetbrains.python.testing.PythonTestConfigurationType
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.function.Function
import kotlin.io.path.createTempDirectory
import kotlin.io.path.pathString

// Twisted trial test case. Most of the tests fail on Windows.
@DisabledOnOs(OS.WINDOWS)
@RunOnEnvironments(PredefinedPyEnvironments.VENV_3_12)
internal class PythonTrialTest : PythonUnitTestingLikeTest<PyTrialTestProcessRunner>() {
  override fun createTestRunner(config: TestRunnerConfig) = PyTrialTestProcessRunner(config.scriptName, config.rerunFailedTests)
  @Test
  fun testEscape() {
    runner.get().run(object : PyUnitTestLikeProcessWithConsoleTestTask<PyTrialTestProcessRunner>(
      relativePathToTestData = "/testRunner/env/trial/",
      myScriptName = "test_exception.py",
      processRunnerCreator = Function { createTestRunner(it) },
      isToFullPath = true) {

      override fun checkTestResults(runner: PyTrialTestProcessRunner, stdout: String, stderr: String, all: String, exitCode: Int) {
        Assertions.assertEquals(
          "Test tree:\n" +
          "[root](-)\n" +
          ".test_exception(-)\n" +
          "..TestFailure(-)\n" +
          "...testBadCode(-)\n", runner.formattedTestTree,
          "Exception broke test tree")
      }
    })
  }
}


class PyTrialTestProcessRunner(scriptName: String,
                               timesToRerunFailedTests: Int) : PyScriptTestProcessRunner<PyTrialTestConfiguration>(
  PyTrialTestFactory(PythonTestConfigurationType.getInstance()), PyTrialTestConfiguration::class.java, scriptName, timesToRerunFailedTests) {
  override fun configurationCreatedAndWillLaunch(configuration: PyTrialTestConfiguration) {
    super.configurationCreatedAndWillLaunch(configuration)
    configuration.additionalArguments = "--temp-directory=" + createTempDirectory().resolve("trial").pathString
  }
}
