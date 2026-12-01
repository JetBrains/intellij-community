// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python

import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.PythonBinaryPath
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.junit5Tests.framework.env.TestOnEnvironments
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.jetbrains.env.PyExecutionFixtureTestTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ensures that [pyTaskRunnerFixture] runs a [PyExecutionFixtureTestTask] on the environment of each [RunOnEnvironments] invocation.
 */
@RequiresPyEnvConfiguration
@RunOnEnvironments(PredefinedPyEnvironments.VENV_3_12_DJANGO, PredefinedPyEnvironments.VENV_3_13)
internal class PyTaskRunnerFixtureShowCaseTest {
  private val runner by pyTaskRunnerFixture()

  @Test
  fun testSdkOfEnvironment(@PythonBinaryPath python: Path) {
    Assertions.assertEquals("SdkOfEnvironment", runner.testName)
    runner.run(object : PyExecutionFixtureTestTask(null) {
      override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) {
        Assertions.assertEquals(python, Path.of(sdkHome), "The task must run on the Python of the invocation")
        recordVersion("sdkOfEnvironment", readPythonVersion(sdkHome), listOf("3.12", "3.13"))
      }
    })
  }

  @Test
  fun testUnsupportedLanguageLevelIsSkipped() {
    runner.run(object : PyExecutionFixtureTestTask(null) {
      override fun isLanguageLevelSupported(level: LanguageLevel): Boolean = level != LanguageLevel.PYTHON313

      override fun setUp(testName: String) {
        setUps.incrementAndGet()
        super.setUp(testName)
      }

      override fun tearDown() {
        tearDowns.incrementAndGet()
        super.tearDown()
      }

      override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) {
        recordVersion("unsupportedLanguageLevelIsSkipped", readPythonVersion(sdkHome), listOf("3.12"))
      }
    })
  }

  companion object {
    private val setUps = AtomicInteger()
    private val tearDowns = AtomicInteger()

    // A class template runs this after each invocation.
    @JvmStatic
    @AfterAll
    fun checkTearDowns() {
      Assertions.assertEquals(setUps.get(), tearDowns.get(), "Each set up task must be torn down")
    }
  }
}

/**
 * Ensures that [pyTaskRunnerFixture] runs a task on the environment of a [TestOnEnvironments] invocation.
 */
@RequiresPyEnvConfiguration
@PyEnvTestCase
internal class PyTaskRunnerFixtureMethodShowCaseTest {
  private val runner by pyTaskRunnerFixture()

  @TestOnEnvironments(PredefinedPyEnvironments.VENV_3_13)
  fun testSdkOfMethodEnvironment(@PythonBinaryPath python: Path) {
    runner.run(object : PyExecutionFixtureTestTask(null) {
      override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) {
        Assertions.assertEquals(python, Path.of(sdkHome), "The task must run on the Python of the invocation")
        recordVersion("sdkOfMethodEnvironment", readPythonVersion(sdkHome), listOf("3.13"))
      }
    })
  }
}

private val versionsByTest = ConcurrentHashMap<String, MutableSet<String>>()

private fun recordVersion(test: String, version: String, expectedVersions: List<String>) {
  Assertions.assertTrue(version in expectedVersions, "Python $version is not one of $expectedVersions for $test")
  val isNew = versionsByTest.computeIfAbsent(test) { ConcurrentHashMap.newKeySet() }.add(version)
  Assertions.assertTrue(isNew, "Python $version ran twice for $test")
}

private fun readPythonVersion(python: String): String {
  val process = ProcessBuilder(python, "-c", "import sys; print('%d.%d' % sys.version_info[:2])")
    .redirectErrorStream(true)
    .start()
  val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
  Assertions.assertTrue(process.waitFor(60, TimeUnit.SECONDS), "$python did not exit")
  Assertions.assertEquals(0, process.exitValue(), "$python failed: $output")
  return output
}
