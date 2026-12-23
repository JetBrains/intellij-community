// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.testing

import com.intellij.execution.RunManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.jetbrains.env.PyConfigurationProducerForRunner
import com.jetbrains.env.PyProcessWithConsoleTestTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.env.ut.PyScriptTestProcessRunner
import com.jetbrains.env.ut.PyScriptTestProcessRunner.TEST_TARGET_PREFIX
import com.jetbrains.python.testing.PyTestConfiguration
import com.jetbrains.python.testing.PyTestFactory
import com.jetbrains.python.testing.PythonTestConfigurationType
import com.jetbrains.python.tools.sdkTools.SdkCreationType
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

const val DOCTEST_MODULES_ARG = "--doctest-modules"
const val DOCTEST_DIR_PATH = "/testRunner/env/doc/via_pytest"
const val DOCTEST_SIMPLE_PACKAGE = "pkg"
const val DOCTEST_SIMPLE_MODULE = "doctest_simple"
const val DOCTEST_SIMPLE_FILE = "${DOCTEST_SIMPLE_PACKAGE}/${DOCTEST_SIMPLE_MODULE}.py"
const val DOCTEST_SIMPLE_CLASS = "TestFooClass"
const val DOCTEST_SIMPLE_FUN_TRUE = "test_true"
const val DOCTEST_SIMPLE_FUN_FALSE = "test_false"

internal class PyDocTestViaPytestProducer : PyConfigurationProducerForRunner<PyTestConfiguration> {
  override fun createConfiguration(project: Project, configurationClass: Class<PyTestConfiguration>): PyTestConfiguration {
    val configuration = RunManager.getInstance(project).createConfiguration("test", PyTestFactory(PythonTestConfigurationType.getInstance())).configuration
    assert(configurationClass.isInstance(configuration))
    @Suppress("UNCHECKED_CAST")
    configuration as PyTestConfiguration
    configuration.additionalArguments += DOCTEST_MODULES_ARG
    return configuration
  }
}

class PyDocTestViaPytestRunner(scriptName: String, timesToRerun: Int = 0)
  : PyScriptTestProcessRunner<PyTestConfiguration>(scriptName, PyDocTestViaPytestProducer(), PyTestConfiguration::class.java, timesToRerun)

internal abstract class DocTestViaPytestTask(private val target: String,
                                             private val timesToRerun: Int = 0,
                                             relativePath: String = DOCTEST_DIR_PATH,
                                             sdkCreationType: SdkCreationType = SdkCreationType.EMPTY_SDK)
  : PyProcessWithConsoleTestTask<PyDocTestViaPytestRunner>(relativePath, sdkCreationType) {
  override fun createProcessRunner(): PyDocTestViaPytestRunner = PyDocTestViaPytestRunner(target, timesToRerun)
}

@RunOnEnvironments(PredefinedPyEnvironments.VENV_3_8_FULL, PredefinedPyEnvironments.VENV_3_9, PredefinedPyEnvironments.VENV_3_12_DJANGO)
class PythonDocTestingViaPytestTest {
  private val runner by pyTaskRunnerFixture()

  @Test
  fun testConfigurationProducer() {
    runner.run(CreateConfigurationByFileTask(PyTestFactory.id, PyTestConfiguration::class.java, "doctest_via_pytest_test.py"))
  }

  @Test
  fun testScript() {
    runner.run(object : DocTestViaPytestTask(DOCTEST_SIMPLE_FILE) {
      override fun checkTestResults(runner: PyDocTestViaPytestRunner, stdout: String, stderr: String, all: String, exitCode: Int) {
        assertEquals(3, runner.passedTestsCount)
        assertEquals(2, runner.failedTestsCount)
        val test = runner.findTestByName("${DOCTEST_SIMPLE_PACKAGE}_${DOCTEST_SIMPLE_MODULE}_${DOCTEST_SIMPLE_CLASS}_$DOCTEST_SIMPLE_FUN_FALSE")
        assertEquals("$DOCTEST_SIMPLE_FILE:25 ([doctest] pkg.doctest_simple.TestFooClass.test_false)",
                     test.errorMessage?.trim()?.let { FileUtil.toSystemIndependentName(it) })
      }
    })
  }

  @Test
  fun testClass() {
    runner.run(object : DocTestViaPytestTask("$TEST_TARGET_PREFIX$DOCTEST_SIMPLE_PACKAGE.$DOCTEST_SIMPLE_MODULE.$DOCTEST_SIMPLE_CLASS") {
      override fun checkTestResults(runner: PyDocTestViaPytestRunner, stdout: String, stderr: String, all: String, exitCode: Int) {
        Assertions.assertTrue(runner.findTestByName("${DOCTEST_SIMPLE_PACKAGE}_${DOCTEST_SIMPLE_MODULE}_$DOCTEST_SIMPLE_CLASS").isPassed)
      }
    })
  }

  @Test
  fun testFunTrue() {
    runner.run(object : DocTestViaPytestTask("$TEST_TARGET_PREFIX$DOCTEST_SIMPLE_PACKAGE.$DOCTEST_SIMPLE_MODULE.$DOCTEST_SIMPLE_CLASS.$DOCTEST_SIMPLE_FUN_TRUE") {
      override fun checkTestResults(runner: PyDocTestViaPytestRunner, stdout: String, stderr: String, all: String, exitCode: Int) {
        Assertions.assertTrue(runner.findTestByName("${DOCTEST_SIMPLE_PACKAGE}_${DOCTEST_SIMPLE_MODULE}_${DOCTEST_SIMPLE_CLASS}_$DOCTEST_SIMPLE_FUN_TRUE").isPassed)
      }
    })
  }

  @Test
  fun testFunFalse() {
    runner.run(object : DocTestViaPytestTask("$TEST_TARGET_PREFIX$DOCTEST_SIMPLE_PACKAGE.$DOCTEST_SIMPLE_MODULE.$DOCTEST_SIMPLE_CLASS.$DOCTEST_SIMPLE_FUN_FALSE", 1) {
      override fun checkTestResults(runner: PyDocTestViaPytestRunner, stdout: String, stderr: String, all: String, exitCode: Int) {
        val test = runner.findTestByName("${DOCTEST_SIMPLE_PACKAGE}_${DOCTEST_SIMPLE_MODULE}_${DOCTEST_SIMPLE_CLASS}_$DOCTEST_SIMPLE_FUN_FALSE")
        Assertions.assertFalse(test.isPassed)
        assertEquals("$DOCTEST_SIMPLE_FILE:25 ([doctest] pkg.doctest_simple.TestFooClass.test_false)",
                     test.errorMessage?.trim()?.let { FileUtil.toSystemIndependentName(it) })
      }
    })
  }
}