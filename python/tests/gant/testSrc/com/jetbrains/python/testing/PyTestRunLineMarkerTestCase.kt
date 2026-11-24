// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.execution.lineMarker.RunLineMarkerContributor.Info
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.TestDataPath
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
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/pyTestLineMarker")
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
abstract class PyTestRunLineMarkerTestCase {
  companion object {
    @JvmStatic
    protected val projectFixture = pyTestProjectFixture()

    @JvmStatic
    protected val moduleFixture = projectFixture.pyTestModuleFixture()

    const val TESTS_DIR = "/pyTestLineMarker/"
    const val PYTHON_FILE = "pythonFile.py"
    const val FIXTURE_FILE = "fixtureTest.py"
    const val PYTHON_FILE_WITH_NESTED_CLASSES = "nestedTest.py"
  }

  protected val py by pyTestFixture(moduleFixture)

  protected open fun getTestDataPath(): String = PythonTestUtil.getTestDataPath() + TESTS_DIR

  @BeforeEach
  fun setUpPyTestRunLineMarker() {
    py.fixture.testDataPath = getTestDataPath()
    TestRunnerService.getInstance(py.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
    py.fixture.copyDirectoryToProject("", "")
  }

  protected fun getCaretElement(fileName: String): PsiElement? {
    val psiFile = configureByFile(fileName)
    assertNotNull(psiFile, "Can't find test file")
    val element = runReadActionBlocking { psiFile?.findElementAt(py.fixture.caretOffset) }
    assertNotNull(element, "Can't find caret element")
    return element
  }

  protected open fun configureByFile(fileName: String): PsiFile? = py.fixture.configureByFile(fileName)

  private fun getInfo(element: PsiElement, lineMarkerContributor: RunLineMarkerContributor): Info? =
    runReadActionBlocking { lineMarkerContributor.getInfo(element) }

  protected fun assertInfoFound(element: PsiElement, lineMarkerContributor: RunLineMarkerContributor) {
    val info = getInfo(element, lineMarkerContributor)
    assertNotNull(info, "Info is not found")
    if (info != null) {
      assertNotNull(info.icon, "Run icon is not found")
    }
  }

  protected fun assertInfoNotFound(element: PsiElement, lineMarkerContributor: RunLineMarkerContributor) {
    assertNull(getInfo(element, lineMarkerContributor), "Info is found")
  }

  @Test
  fun testPythonFile() {
    val lineMarkerContributor = PyTestLineMarkerContributor()
    val element = getCaretElement(PYTHON_FILE)
    if (element != null) {
      assertInfoFound(element, lineMarkerContributor)
    }
  }

  @Test
  fun testFixtureWithTestPrefix() {
    val lineMarkerContributor = PyTestLineMarkerContributor()

    py.fixture.configureByText(FIXTURE_FILE, """
      import pytest

      @pytest.fixture
      def <caret>test_fixture():
          return 42

      def test_actual():
          assert True
    """.trimIndent())

    val fixtureElement = runReadActionBlocking { py.fixture.file.findElementAt(py.fixture.caretOffset) }
    assertNotNull(fixtureElement)
    assertInfoNotFound(fixtureElement!!, lineMarkerContributor)
  }

  @Test
  fun testNestedTestClass() {
    val lineMarkerContributor = PyTestLineMarkerContributor()
    val element = getCaretElement(PYTHON_FILE_WITH_NESTED_CLASSES)
    if (element != null) {
      assertInfoFound(element, lineMarkerContributor)
    }
  }
}