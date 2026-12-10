// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.IdempotenceChecker
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.testing.pyTestFixtures.PyTextFixtureTypeProvider
import com.jetbrains.python.testing.pyTestFixtures.isFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The parameters of the tests of a class share one fixture scan. */
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
@TestFor(classes = [PyCodeInsightCounters::class])
class PyTestFixtureLookupWorkTest : PyCodeInsightTestCase() {
  private lateinit var originalFactory: PyAbstractTestFactory<*>

  @BeforeEach
  fun selectPyTestRunner() {
    val testRunnerService = TestRunnerService.getInstance(myFixture.module)
    originalFactory = testRunnerService.selectedFactory
    testRunnerService.selectedFactory = PythonTestConfigurationType.getInstance().pyTestFactory
  }

  @AfterEach
  fun restoreTestRunner() {
    TestRunnerService.getInstance(myFixture.module).selectedFactory = originalFactory
  }

  @Test
  fun `the parameters of the tests of a class scan the fixtures once`() {
    val file = configureTests()
    val parameters = fixtureParameters(file)
    assertEquals(3 * TESTS, parameters.size)
    // A test recomputes a cached value at random to check that it is idempotent, and that would add scans
    IdempotenceChecker.disableRandomChecksUntil(myFixture.testRootDisposable)

    var fixtures = emptyList<Boolean>()
    var classes = 0
    val counts = PyCodeInsightCounters.countOnCurrentThread {
      fixtures = runReadActionBlocking {
        val context = TypeEvalContext.codeAnalysis(file.project, file)
        classes = 1 + file.findTopLevelClass("TestA")!!.getAncestorClasses(context).size
        parameters.map { it.isFixture(context) }
      }
    }

    assertEquals((0 until TESTS).flatMap { listOf(true, true, false) }, fixtures)
    // One scan of the stub index and one scan of the methods of the class and of each of its ancestors
    assertEquals(1L + classes, counts.getValue(Counter.PYTEST_FIXTURE_SCANS), "Counts: $counts")
  }

  @Test
  fun `a new fixture of the class is a fixture for the parameters of its tests`() {
    val file = configureTests()

    fun fixtures(): List<Boolean> = runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      fixtureParameters(file).take(3).map { it.isFixture(context) }
    }

    assertEquals(listOf(true, true, false), fixtures())
    WriteCommandAction.runWriteCommandAction(file.project) {
      val documentManager = PsiDocumentManager.getInstance(file.project)
      val document = checkNotNull(documentManager.getDocument(file)) { "No document of the file" }
      document.insertString(document.textLength, "\n    @pytest.fixture\n    def no_fixture(self): ...\n")
      documentManager.commitDocument(document)
    }
    assertEquals(listOf(true, true, true), fixtures())
  }

  @Test
  @TestFor(issues = ["PY-94431"], classes = [PyTextFixtureTypeProvider::class])
  fun `the types of the parameters scan no fixture when pytest is missing and is not the runner`() {
    TestRunnerService.getInstance(myFixture.module).selectedFactory = originalFactory
    assertEquals(0L, fixtureScansOfParameterTypes())
  }

  @Test
  @TestFor(issues = ["PY-94431"], classes = [PyTextFixtureTypeProvider::class])
  fun `the types of the parameters scan the fixtures when pytest is in the project`() {
    TestRunnerService.getInstance(myFixture.module).selectedFactory = originalFactory
    runInEdtAndWait { myFixture.addFileToProject("pytest.py", "def fixture(function): return function") }
    assertTrue(fixtureScansOfParameterTypes() > 0)
  }

  private fun fixtureScansOfParameterTypes(): Long {
    val file = myFixture.configureByText("test_numbers.py", """
      class TestNumbers:
          def number(self): ...
          def test_number(self, number): ...
    """.trimIndent())
    IdempotenceChecker.disableRandomChecksUntil(myFixture.testRootDisposable)
    val counts = PyCodeInsightCounters.countOnCurrentThread {
      runReadActionBlocking {
        val context = TypeEvalContext.codeAnalysis(file.project, file)
        PsiTreeUtil.findChildrenOfType(file, PyNamedParameter::class.java).forEach { context.getType(it) }
      }
    }
    return counts.getValue(Counter.PYTEST_FIXTURE_SCANS)
  }

  private fun configureTests(): PyFile {
    runInEdtAndWait {
      myFixture.addFileToProject("_pytest/fixtures.py", "def fixture(function):\n    return function\n")
      myFixture.addFileToProject("pytest/__init__.py", "from _pytest.fixtures import fixture as fixture")
    }
    val code = buildString {
      appendLine("import pytest")
      appendLine()
      appendLine("@pytest.fixture")
      appendLine("def top_fixture(): ...")
      appendLine()
      appendLine("class TestA:")
      appendLine("    @pytest.fixture")
      appendLine("    def class_fixture(self): ...")
      for (i in 0 until TESTS) appendLine("    def test_$i(self, top_fixture, class_fixture, no_fixture): ...")
    }
    return myFixture.configureByText("test_fixtures.py", code) as PyFile
  }

  private fun fixtureParameters(file: PyFile): List<PyNamedParameter> = runReadActionBlocking {
    PsiTreeUtil.findChildrenOfType(file, PyNamedParameter::class.java).filter { it.name != "self" }
  }

  private companion object {
    const val TESTS = 30
  }
}
