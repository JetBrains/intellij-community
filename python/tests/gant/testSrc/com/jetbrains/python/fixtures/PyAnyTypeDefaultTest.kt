package com.jetbrains.python.fixtures

import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.psi.types.PyAnyType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verifies the default-on / opt-out wiring for the `python.type.any` engine in the `pyTestFixture` fixture:
 * it is enabled by default for every test, and [PyAnyTypeDisabled] opts a single test out.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Typing
@Layers.Functional
class PyAnyTypeDefaultTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testEnabledByDefault() {
    assertTrue(Registry.get(PyAnyType.REGISTRY_KEY).asBoolean(),
               "python.type.any must be enabled by default in pyTestFixture tests")
  }

  @PyAnyTypeDisabled
  @Test
  fun testDisabledByAnnotation() {
    assertFalse(Registry.get(PyAnyType.REGISTRY_KEY).asBoolean(),
                "@PyAnyTypeDisabled must opt the test out of python.type.any")
  }
}
