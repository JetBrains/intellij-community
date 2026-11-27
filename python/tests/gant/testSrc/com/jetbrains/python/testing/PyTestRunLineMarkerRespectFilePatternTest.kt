package com.jetbrains.python.testing

import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.execution.lineMarker.RunLineMarkerContributor.Info
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
class PyTestRunLineMarkerRespectFilePatternTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + TESTS_DIR)

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    private const val TESTS_DIR = "/pyTestLineMarker/"
  }

  @BeforeEach
  fun setUp() {
    TestRunnerService.getInstance(py.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
    py.fixture.copyDirectoryToProject("", "")
  }

  private fun configureByFile(fileName: String): PsiFile? = py.fixture.configureByFile(fileName)

  private fun getCaretElement(fileName: String): PsiElement? {
    val psiFile = configureByFile(fileName)
    assertNotNull(psiFile, "Can't find test file")
    val element = timeoutRunBlocking { readAction { psiFile?.findElementAt(py.fixture.caretOffset) } }
    assertNotNull(element, "Can't find caret element")
    return element
  }

  private fun getInfo(element: PsiElement, lineMarkerContributor: RunLineMarkerContributor): Info? =
    timeoutRunBlocking { readAction { lineMarkerContributor.getInfo(element) } }

  private fun assertInfoNotFound(element: PsiElement, lineMarkerContributor: RunLineMarkerContributor) {
    assertNull(getInfo(element, lineMarkerContributor), "Info is found")
  }

  @Test
  fun testNoGutterForNonTestModule() {
    val lineMarkerContributor = PyTestLineMarkerContributor()
    val element = getCaretElement("module.py")
    if (element != null) {
      assertInfoNotFound(element, lineMarkerContributor)
    }
  }
}