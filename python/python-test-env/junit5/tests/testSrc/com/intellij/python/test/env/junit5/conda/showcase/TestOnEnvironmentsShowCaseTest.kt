// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.test.env.junit5.conda.showcase

import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.PythonBinaryPath
import com.intellij.python.junit5Tests.framework.env.TestOnEnvironments
import com.intellij.python.junit5Tests.framework.env.pyInterpreterFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.python.test.env.core.matches
import com.intellij.python.test.env.core.parsePythonVersion
import com.intellij.python.test.env.junit5.RunOnEnvironmentsExtension
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.TestInfo
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Ensures that each [TestOnEnvironments] invocation gives its own environment to [PythonBinaryPath] and to an instance fixture.
 */
@PyEnvTestCase
internal class TestOnEnvironmentsShowCaseTest {
  private val projectFixture = projectFixture()
  private val interpreterFixture by projectFixture.pyProjectFixture().pyInterpreterFixture()

  @TestOnEnvironments(PredefinedPyEnvironments.VANILLA_3_13, PredefinedPyEnvironments.VANILLA_3_14)
  fun runsOnTwoEnvironments(@PythonBinaryPath python: Path, testInfo: TestInfo) {
    checkInvocation(python, testInfo, BOTH_VERSIONS)
  }

  @OnLatestPython
  fun runsOnEnvironmentOfComposedAnnotation(@PythonBinaryPath python: Path, testInfo: TestInfo) {
    checkInvocation(python, testInfo, LATEST_VERSION)
  }

  private fun checkInvocation(python: Path, testInfo: TestInfo, expectedVersions: List<String>) {
    Assertions.assertEquals(python, interpreterFixture.env.pythonPath, "The instance fixture must have the environment of the invocation")
    val version = readPythonVersion(python)
    Assertions.assertTrue(version in expectedVersions, "Python $version is not one of $expectedVersions")
    val methodName = testInfo.testMethod.orElseThrow().name
    val isNew = versionsByMethod.computeIfAbsent(methodName) { ConcurrentHashMap.newKeySet() }.add(version)
    Assertions.assertTrue(isNew, "Python $version ran twice for $methodName")
  }

  @TestOnEnvironments(PredefinedPyEnvironments.VANILLA_3_14)
  private annotation class OnLatestPython

  companion object {
    private val BOTH_VERSIONS = listOf("3.13", "3.14")
    private val LATEST_VERSION = listOf("3.14")

    private val versionsByMethod = ConcurrentHashMap<String, MutableSet<String>>()

    @JvmStatic
    @AfterAll
    fun checkAllInvocationsRan() {
      val expected = mapOf(
        "runsOnTwoEnvironments" to BOTH_VERSIONS,
        "runsOnEnvironmentOfComposedAnnotation" to LATEST_VERSION,
      )
      val filter = System.getenv(RunOnEnvironmentsExtension.PYTHON_VERSION_FILTER_VARIABLE)
      for ((methodName, versions) in versionsByMethod) {
        val expectedVersions = expected.getValue(methodName).filter { filter == null || parsePythonVersion(it).matches(filter) }
        Assertions.assertEquals(expectedVersions.toSet(), versions, "Invocations of $methodName")
      }
    }

    private fun readPythonVersion(python: Path): String {
      val process = ProcessBuilder(python.toString(), "-c", "import sys; print('%d.%d' % sys.version_info[:2])")
        .redirectErrorStream(true)
        .start()
      val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
      Assertions.assertTrue(process.waitFor(60, TimeUnit.SECONDS), "$python did not exit")
      Assertions.assertEquals(0, process.exitValue(), "$python failed: $output")
      return output
    }
  }
}
