// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.registry.Registry
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.binaryPathString
import com.intellij.python.sdk.backend.removeTestInterpreter
import com.intellij.python.test.env.core.PyEnvironment
import com.intellij.python.test.env.core.PyEnvironmentSpec
import com.intellij.python.test.env.junit5.RunOnEnvironmentsExtension
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.jetbrains.python.psi.LanguageLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assumptions
import kotlin.jvm.optionals.getOrNull

private val LOG = logger<PyTaskRunner>()

/**
 * Runs one [PyTestTask] on the Python environment of the current test.
 * Get it from [pyTaskRunnerFixture].
 */
@TestOnly
@ApiStatus.Internal
class PyTaskRunner internal constructor(
  private val environment: PyEnvironment,
  private val spec: PyEnvironmentSpec<*>,
  /** The name that [PyTestTask.setUp] gets: the name of the test method without the `test` prefix. */
  val testName: String,
) {
  private val description: String
    get() = "provider: ${spec.javaClass.simpleName} (Python ${spec.pythonVersion})"

  /**
   * Sets up [task], adds the interpreter of the environment to the project of [task], and runs [task] on it.
   * At the end, removes the interpreter and tears down [task]. The caller owns the environment, so this does not close it.
   * The run enables the debug logging of [PyExecutionFixtureTestTask.getClassesToEnableDebug] for the project of [task].
   * When [PyTestTask.isLanguageLevelSupported] rejects the environment, the test is skipped after the teardown.
   * A checked exception of the task becomes a [PyEnvWrappingException]. Use [runWithException] to get the checked exception.
   */
  fun run(task: PyTestTask) {
    val languageLevel = checkNotNull(LanguageLevel.fromPythonVersion(spec.pythonVersion.toString())) { "No language level for $description" }
    var interpreter: PythonInterpreter? = null
    var languageLevelSupported = true
    LOG.warn("Running on environment: $description")
    try {
      task.setUp(testName)
      // This old environment has no PyProject: it adds its interpreter to the registry itself, owned by the env dir.
      val preparedInterpreter = runBlocking(Dispatchers.IO) { environment.prepareInterpreter(task.project) }
      interpreter = preparedInterpreter
      if (task.isLanguageLevelSupported(languageLevel)) {
        if (task is PyExecutionFixtureTestTask) {
          // Will be disabled automatically on project disposing.
          TestLoggerFactory.enableDebugLogging(task.project, *task.classesToEnableDebug.toTypedArray())
        }
        task.runTestOn(preparedInterpreter.binaryPathString, preparedInterpreter)
      }
      else {
        LOG.warn("Skipping environment $description (language level $languageLevel not supported)")
        languageLevelSupported = false
      }
    }
    catch (e: Exception) {
      if (e !is RuntimeException) throw PyEnvWrappingException(e)
      LOG.warn("Test failed on environment $description")
      throw e
    }
    catch (e: Error) {
      LOG.warn("Test failed on environment $description")
      throw e
    }
    finally {
      try {
        val registeredInterpreter = interpreter
        if (registeredInterpreter != null) {
          runBlocking(Dispatchers.IO) {
            PythonInterpreterRegistry.getInstance(task.project).removeTestInterpreter(registeredInterpreter)
          }
        }
      }
      finally {
        // Teardown should be called on the main thread because fixture teardown checks for
        // thread leaks, and blocked main thread is considered as leaked.
        try {
          task.tearDown()
        }
        catch (e: Exception) {
          throw RuntimeException("Couldn't tear down task", e)
        }
      }
    }
    Assumptions.assumeTrue(languageLevelSupported) {
      "${task.javaClass.name} does not support language level $languageLevel of $description"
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
 * Gives a [PyTaskRunner] for the Python environment of the current test.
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
  initialized(PyTaskRunner(environment, spec, testMethod.name.removePrefix("test"))) {
    debugpyKey.resetToDefault()
  }
}
