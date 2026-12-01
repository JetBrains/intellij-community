// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env

import com.intellij.openapi.util.registry.Registry
import com.intellij.python.test.env.core.PyEnvironment
import com.intellij.python.test.env.core.PyEnvironmentSpec
import com.intellij.python.test.env.junit5.RunOnEnvironmentsExtension
import com.intellij.testFramework.UsefulTestCase
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assumptions
import kotlin.jvm.optionals.getOrNull

/**
 * Runs one [PyTestTask] on the Python environment of the current test, as the JUnit 4 [PyEnvTestCase] runs it on one environment.
 * Get it from [pyTaskRunnerFixture].
 */
@TestOnly
@ApiStatus.Internal
class PyTaskRunner internal constructor(
  private val environment: PyEnvironment,
  private val spec: PyEnvironmentSpec<*>,
  /** The name that [PyTestTask.setUp] gets: the name of the test method, as the JUnit 4 `getTestName(false)` gives it. */
  val testName: String,
) {
  /**
   * Sets up [task], runs it on the environment and tears it down.
   * When [PyTestTask.isLanguageLevelSupported] rejects the environment, the test is skipped after the teardown.
   * A checked exception of the task becomes a [PyEnvWrappingException]. Use [runWithException] to get the checked exception.
   */
  fun run(task: PyTestTask) {
    val testEnvironment = existingPyTestEnvironment(environment, spec)
    val outcome = PyEnvTaskRunner.runOnEnvironment(task, testName, testEnvironment, null, true, ArrayList())
    Assumptions.assumeTrue(outcome != PyEnvTaskRunner.EnvironmentRunOutcome.SKIPPED_LANGUAGE_LEVEL) {
      "${task.javaClass.name} does not support language level ${PyEnvTaskRunner.getLanguageLevel(testEnvironment)} " +
      "of ${testEnvironment.description}"
    }
  }

  /** Like [run], but throws the checked exception of [task]. */
  @Throws(Exception::class)
  fun runWithException(task: PyTestTask) {
    try {
      run(task)
    }
    catch (e: PyEnvWrappingException) {
      throw e.causeException
    }
  }
}

/**
 * Gives a [PyTaskRunner] for the Python environment of the current test. Use it to port a JUnit 4 [PyEnvTestCase] test.
 *
 * The environment comes from [RunOnEnvironmentsExtension.getPythonEnvironment], so the fixture works with
 * `@RunOnEnvironments`, `@TestOnEnvironments` and a plain `@PyEnvTestCase`. Make it an instance fixture:
 * a fixture in a companion object has no test method and fails.
 * The fixture sets the registry key `debugpy.dap.is.enable` to `false`, and resets it to the default at the end of the test.
 *
 * Example:
 * ```kotlin
 * @RequiresPyEnvConfiguration
 * @RunOnEnvironments(PredefinedPyEnvironments.VENV_3_12_DJANGO, PredefinedPyEnvironments.VENV_3_13)
 * class MyEnvTest {
 *   private val runner by pyTaskRunnerFixture()
 *
 *   @Test
 *   fun testFoo() = runner.run(object : PyExecutionFixtureTestTask(null) {
 *     override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) { ... }
 *   })
 * }
 * ```
 */
@TestOnly
@ApiStatus.Internal
fun pyTaskRunnerFixture(): TestFixture<PyTaskRunner> = testFixture { context ->
  val extensionContext = context.extensionContext
  val testMethod = checkNotNull(extensionContext.testMethod.getOrNull()) {
    "pyTaskRunnerFixture() needs a test method. Make it an instance fixture, not a fixture in a companion object."
  }
  val environment = RunOnEnvironmentsExtension.getPythonEnvironment(extensionContext)
  val spec = RunOnEnvironmentsExtension.getPythonEnvironmentSpec(extensionContext)
  // Community test classpaths do not define the key, so `setValue(false, disposable)` fails to read the old value.
  val debugpyKey = Registry.get("debugpy.dap.is.enable")
  debugpyKey.setValue(false)
  initialized(PyTaskRunner(environment, spec, UsefulTestCase.getTestName(testMethod.name, false))) {
    debugpyKey.resetToDefault()
  }
}
