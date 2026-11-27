package com.jetbrains.python.testing.autoDetectTests

import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.findPythonInterpreterForTests
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.PythonPackageManagerProvider
import com.jetbrains.python.packaging.management.TestPackageManagerProvider
import com.jetbrains.python.testing.PyAbstractTestFactory
import com.jetbrains.python.testing.PyTestFactory
import com.jetbrains.python.testing.PyUnitTestFactory
import com.jetbrains.python.testing.PythonTestConfigurationType
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.TestRunner
@Components.Unittest
@Layers.Functional
class PyAutoDetectionConfigurationFactoryTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  private lateinit var autoDetectFactory: PyAutoDetectionConfigurationFactory

  @BeforeEach
  fun setUp() {
    autoDetectFactory = PythonTestConfigurationType.getInstance().autoDetectFactory
  }

  @Test
  fun testPytestDetected() {
    doTestAutoDetection(arrayOf("pytest"), PyTestFactory::class.java)
  }

  @Test
  fun testUnitTestFallbackWhenNoPackages() {
    doTestAutoDetection(emptyArray(), PyUnitTestFactory::class.java)
  }

  @Test
  fun testPytestPreferredOverNose() {
    doTestAutoDetection(arrayOf("nose", "pytest"), PyTestFactory::class.java)
  }

  private fun doTestAutoDetection(installedPackages: Array<String>, expectedFactoryClass: Class<out PyAbstractTestFactory<*>>) {
    val interpreter = findPythonInterpreterForTests(py.fixture.module) ?: error("No interpreter for ${py.fixture.module.name}")
    mockInstalledPackages(*installedPackages)
    val factory = autoDetectFactory.getFactory(interpreter, py.fixture.project)

    assertTrue(expectedFactoryClass.isInstance(factory))
  }

  private fun mockInstalledPackages(vararg packageNames: String) {
    val packages = packageNames.map { PythonPackage(it, "1.0.0", false) }
    val provider = TestPackageManagerProvider().withPackageInstalled(*packages.toTypedArray())
    ExtensionTestUtil.maskExtensions(
      PythonPackageManagerProvider.EP_NAME,
      listOf(provider),
      py.testRootDisposable
    )
  }
}
