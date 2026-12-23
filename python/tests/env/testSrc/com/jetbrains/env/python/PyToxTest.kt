// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python

import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.jetbrains.env.PyAbstractTestProcessRunner
import com.jetbrains.env.PyProcessWithConsoleTestTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.python.testing.tox.PyToxConfiguration
import com.jetbrains.python.testing.tox.PyToxConfigurationFactory
import com.jetbrains.python.testing.tox.PyToxTestTools
import com.jetbrains.python.tools.sdkTools.SdkCreationType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Runs tox through its run configuration and checks the test tree.
 *
 * The tox environments have no Python version in the name, so tox creates them with the interpreter that runs it.
 */
@RunOnEnvironments(PredefinedPyEnvironments.VENV_3_12_TOX)
class PyToxTest {
  private val runner by pyTaskRunnerFixture()

  /** Each tox environment is a suite with the unittest tests in it. A rerun starts only the environments that failed. */
  @Test
  fun rerunStartsOnlyFailedEnvironment() {
    val secondTree = """
      .second(-)
      ..test_spam(-)
      ...SpamTest(-)
      ....test_always_passes(+)
      ....test_passes_in_first(-)
    """.trimIndent()
    runner.run(ToxTask("toxUnitTest", timesToRerunFailedTests = 1) { step ->
      if (step == 0) {
        """
          |Test tree:
          |[root](-)
          |.first(+)
          |..test_spam(+)
          |...SpamTest(+)
          |....test_always_passes(+)
          |....test_passes_in_first(+)
          |$secondTree
          |
        """.trimMargin()
      }
      else {
        "Test tree:\n[root](-)\n$secondTree\n"
      }
    })
  }

  @Test
  fun runsOnlySelectedEnvironment() {
    runner.run(ToxTask("toxUnitTest", configure = { PyToxTestTools.setRunOnlyEnvs(it, "first") }) {
      """
        Test tree:
        [root](+)
        .first(+)
        ..test_spam(+)
        ...SpamTest(+)
        ....test_always_passes(+)
        ....test_passes_in_first(+)

      """.trimIndent()
    })
  }

  /** Tox gets the arguments of the configuration, and passes the ones after `--` to pytest. */
  @Test
  fun passesArgumentsToPytest() {
    runner.run(ToxTask("toxPyTest", configure = { PyToxTestTools.setArguments(it, "--", "-k", "test_selected") }) {
      """
        Test tree:
        [root](+)
        .spam(+)
        ..test_spam(+)
        ...test_selected(+)

      """.trimIndent()
    })
  }

  private class ToxTask(
    testData: String,
    private val timesToRerunFailedTests: Int = 0,
    private val configure: (PyToxConfiguration) -> Unit = {},
    private val expectedTree: (step: Int) -> String,
  ) : PyProcessWithConsoleTestTask<PyAbstractTestProcessRunner<PyToxConfiguration>>("/toxtest/$testData/", SdkCreationType.EMPTY_SDK) {

    override fun createProcessRunner(): PyAbstractTestProcessRunner<PyToxConfiguration> =
      object : PyAbstractTestProcessRunner<PyToxConfiguration>(
        PyToxConfigurationFactory.INSTANCE, PyToxConfiguration::class.java, timesToRerunFailedTests,
      ) {
        override fun configurationCreatedAndWillLaunch(configuration: PyToxConfiguration) {
          super.configurationCreatedAndWillLaunch(configuration)
          configure(configuration)
        }
      }

    override fun checkTestResults(
      runner: PyAbstractTestProcessRunner<PyToxConfiguration>, stdout: String, stderr: String, all: String, exitCode: Int,
    ) {
      assertEquals(expectedTree(runner.currentRerunStep), runner.formattedTestTree, all)
    }
  }
}
