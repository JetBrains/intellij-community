// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyDependencyTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.jetbrains.python.PyNames
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.packaging.common.PythonSimplePackageDetails
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.PythonPackageManagerProvider
import com.jetbrains.python.packaging.management.RequirementsProviderType
import com.jetbrains.python.packaging.management.TestPackageManagerProvider
import com.jetbrains.python.packaging.management.TestPackageRepository
import com.jetbrains.python.packaging.management.TestPythonPackageManager
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.PythonSdkType
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * Creates a [PyDependencyTestFixture], the JUnit 6 replacement of `PythonDependencyTestCase`. Declare it as an instance
 * property:
 *
 * ```kotlin
 * private val py by pyDependencyFixture("completion")
 * ```
 *
 * Each test gets a new opened project of [pyTestProjectFixture] with a Python module of [pyTestModuleFixture]. The
 * light project of `PythonDependencyTestCase` had the test name in its descriptor, so each test also got a new project.
 * The module has a mock interpreter of the latest language level. Its mock SDK is the `MockSdk` directory of the Python
 * test data with the type [PythonSdkType], as in `PythonDependencyTestCase`.
 *
 * The test data path is [subdirectory] in `requirements` of the Python test data, as `getBasePath()` of
 * `PythonDependencyTestCase` and its subclasses.
 */
@TestOnly
fun pyDependencyFixture(subdirectory: String = ""): TestFixture<PyDependencyTestFixture> = testFixture("pyDependencyFixture") {
  val languageLevel = LanguageLevel.getLatest()
  val moduleFixture = pyTestProjectFixture().pyTestModuleFixture(languageLevel = languageLevel, mockSdk = {
    PythonMockSdk.create("Mock ${PyNames.PYTHON_SDK_ID_NAME} ${languageLevel.toPythonVersion()}",
                         "${PythonTestUtil.getTestDataPath()}/MockSdk", PythonSdkType.getInstance(), languageLevel)
  })
  val testDataPath = "${PythonTestUtil.getTestDataPath()}/requirements" + if (subdirectory.isEmpty()) "" else "/$subdirectory"
  initialized(pyTestFixture("pyDependencyTestFixture", moduleFixture, testDataPath, ::PyDependencyTestFixture).init()) {}
}

/**
 * The package manager mocks and the completion checks of `PythonDependencyTestCase` on a [PyTestFixture]. Create it
 * with [pyDependencyFixture].
 */
@TestOnly
class PyDependencyTestFixture internal constructor(fixture: CodeInsightTestFixture, testMethodName: String) : PyTestFixture(fixture, testMethodName) {

  /** Replaces the package manager providers with [provider] until the end of the test. */
  fun initTestPackageManager(provider: TestPackageManagerProvider) {
    ExtensionTestUtil.maskExtensions(PythonPackageManagerProvider.EP_NAME, listOf(provider), testRootDisposable)
  }

  /** Makes the repository of the package manager hold the packages [packageNames]. */
  fun mockPackageNames(packageNames: List<String>) {
    initTestPackageManager(TestPackageManagerProvider().withPackageNames(packageNames))
  }

  /** Makes the repository of the package manager hold the package [packageName] with [availableVersions]. */
  fun mockPackageDetails(packageName: String, availableVersions: List<String>) {
    val provider = TestPackageManagerProvider()
      .withPackageNames(listOf(packageName))
      .withPackageDetails(PythonSimplePackageDetails(packageName, availableVersions, TestPackageRepository(emptySet())))
    initTestPackageManager(provider)
  }

  /** Checks that the lookup is not empty and contains each of [expected], as `UsefulTestCase.assertContainsElements`. */
  fun checkCompletionResults(vararg expected: String) {
    val actual = lookupElementStrings()
    assertEquals(expected.toSet(), actual.filterTo(LinkedHashSet()) { it in expected }, actual.joinToString("\n"))
  }

  /**
   * Checks that the lookup is not empty and contains [expected] in this order, maybe with other elements between them,
   * as `UsefulTestCase.assertContainsOrdered`.
   */
  fun checkCompletionResultsOrdered(vararg expected: String) {
    val actual = lookupElementStrings()
    val remaining = actual.iterator()
    val found = expected.all { element -> remaining.asSequence().any { it == element } }
    if (!found) {
      assertEquals(expected.joinToString("\n"), actual.joinToString("\n"))
    }
  }

  private fun lookupElementStrings(): List<String> {
    val actual = fixture.lookupElementStrings
    assertNotNull(actual)
    assertFalse(actual!!.isEmpty())
    return actual
  }

  /** Configures `<test name>/pyproject.toml` and completes at the caret. */
  suspend fun completeInTomlFile() {
    withContext(Dispatchers.EDT) {
      fixture.configureByFile("${getTestName(true)}/pyproject.toml")
      fixture.completeBasic()
    }
  }

  /** Configures `requirements/<test name>.txt` and completes at the caret. */
  suspend fun completeInRequirementsFile() {
    withContext(Dispatchers.EDT) {
      fixture.configureByFile("requirements/${getTestName(true)}.txt")
      fixture.completeBasic()
    }
  }

  /**
   * Makes [providerType] the dependency file type of the interpreter of the module. Then waits for the initialization of
   * the package manager and for its declared packages, because the inspections read their snapshot.
   */
  suspend fun setDependencyRoot(providerType: RequirementsProviderType) {
    val interpreter = checkNotNull(findPythonInterpreterForTests(module))
    TestPythonPackageManager.setRequirementsProvider(interpreter, providerType)
    // The Python project owns the interpreter, so the manager finds the dependency file next to the module.
    val manager = PythonPackageManager.forPythonInterpreter(interpreter)
    manager.waitForInit()
    manager.listDeclaredPackagesCached()
  }
}
