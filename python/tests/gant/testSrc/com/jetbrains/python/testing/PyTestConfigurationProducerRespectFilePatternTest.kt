package com.jetbrains.python.testing

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.run.PythonRunConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
class PyTestConfigurationProducerRespectFilePatternTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + TEST_DIR)

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    private const val TEST_DIR = "/pyTestConfigurationProducer/"
  }

  @BeforeEach
  fun setUp() {
    // Ensure pytest is the selected factory so PyTestsConfigurationProducer is active
    TestRunnerService.getInstance(py.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
  }

  @Test
  fun testDoNotProducePyTestConfigForNonTestModule() {
    val psiFile = py.fixture.configureByFile("module.py")
    timeoutRunBlocking {
      readAction {
        val element = psiFile.findElementAt(py.fixture.caretOffset)
        assertNotNull(element, "Caret element not found")

        val configurations = ConfigurationContext(element!!).configurationsFromContext
        assertNotNull(configurations, "No configurations produced from context")
        // Exactly one configuration should be produced
        assertEquals(1, configurations!!.size, "Expected exactly one configuration")

        val config: RunConfiguration = configurations[0].configurationSettings.configuration
        // In a non-test module, pytest configuration must NOT be produced; instead, a Python script run configuration is expected
        assertTrue(
          config is PythonRunConfiguration,
          "Expected PythonRunConfiguration for non-test module, but got ${config::class.java}"
        )
      }
    }
  }

  @TestFor(issues = ["PY-94294"])
  @Test
  fun testNonTestModuleIsRejectedWithoutLoadingItsAst() {
    val file = py.fixture.addFileToProject("app/models.py", """
      class Base:
          pass


      class Model(Base):
          def describe(self):
              '''Describes the model.'''
              return 'model'
      """.trimIndent())
    timeoutRunBlocking {
      readAction {
        val context = ConfigurationContext(file)
        val producer = RunConfigurationProducer.EP_NAME.extensionList
          .filterIsInstance<AbstractPythonTestConfigurationProducer<*>>()
          .single { it.configurationClass == PyAbstractTestConfiguration::class.java }

        assertFalse((file as PsiFileImpl).isContentsLoaded)

        assertNull(producer.createConfigurationFromContext(context))
        assertFalse(file.isContentsLoaded,
                    "the file check must reject the file before the test and doctest checks read it")
      }
    }
  }
}
