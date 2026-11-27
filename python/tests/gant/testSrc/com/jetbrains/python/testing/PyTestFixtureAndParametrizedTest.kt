// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection
import com.jetbrains.python.inspections.unusedLocal.PyUnusedParameterInspection
import com.jetbrains.python.testing.pyTestParametrized.PyTestParametrizedInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Test py.test fixtures and parameterized completions and inspections
 */
@TestApplication
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
class PyTestFixtureAndParametrizedTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + testSubfolder)

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    const val testSubfolder = "/testCompletion"
    fun testInspectionStatic(fixture: CodeInsightTestFixture) {
      fixture.configureByFile("test_for_inspection_test.py")
      fixture.enableInspections(PyUnusedLocalVariableInspection::class.java, PyUnusedParameterInspection::class.java,
                                PyTestParametrizedInspection::class.java)
      fixture.checkHighlighting(true, false, true)
    }
  }
  @BeforeEach
  fun setUp() {
    TestRunnerService.getInstance(py.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
  }

  @Test
  fun testInspection() {
    py.fixture.copyDirectoryToProject(".", ".")
    testInspectionStatic(py.fixture)
  }

  @Test
  fun testTypeCompletion() {
    py.fixture.copyDirectoryToProject(".", ".")
    py.fixture.configureByFile("test_parametrized.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.completeBasicAllCarets('\t') } }
    py.fixture.checkResultByFile("after_test_parametrized.txt")
  }

  @Test
  fun testCompletion() {
    py.fixture.copyDirectoryToProject(".", ".")
    py.fixture.configureByFile("test_test.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.completeBasicAllCarets('\t') } }
    py.fixture.checkResultByFile("after_test_test.txt")
  }

  @TestFor(issues = ["PY-54771"])
  @Test
  fun `test usefixtures completion suggests fix on function`() {
    py.fixture.copyDirectoryToProject(".", ".")
    py.fixture.configureByFile("test_usefixtures_completion.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants)
    assertTrue(variants!!.contains("my_fixture"))
    // Built-in pytest fixtures should not be suggested
    assertFalse(variants.contains("tmp_path"))
  }

  @TestFor(issues = ["PY-54771"])
  @Test
  fun `test usefixtures completion suggests fix on class`() {
    py.fixture.copyDirectoryToProject(".", ".")
    py.fixture.configureByFile("test_usefixtures_completion_class.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants)
    assertTrue(variants!!.contains("my_fixture"))
    // Built-in pytest fixtures should not be suggested
    assertFalse(variants.contains("tmp_path"))
  }

  @TestFor(issues = ["PY-54771"])
  @Test
  fun `test usefixtures completion suggests fix on module`() {
    py.fixture.copyDirectoryToProject(".", ".")
    py.fixture.configureByFile("test_usefixtures_completion_module.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants)
    assertTrue(variants!!.contains("my_fixture"))
    // Built-in pytest fixtures should not be suggested
    assertFalse(variants.contains("tmp_path"))
  }

  @Test
  fun testClassLevelParametrizeCompletion() {
    py.fixture.copyDirectoryToProject(".", ".")
    py.fixture.configureByFile("test_class_level_parametrize.py")
    py.fixture.completeBasic()
    val text = py.fixture.editor.document.text
    assertTrue(text.contains("def test_(self, arg"))
  }

  @Test
  fun testRename() {
    py.fixture.configureByFile("test_for_rename.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("spam") } }
    py.fixture.checkResultByFile("test_for_rename.after.py.txt")
  }

  @Test
  fun testRenameParameterWithType() {
    py.fixture.configureByFile("test_rename_parameter_with_type.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("new_fixture") } }
    py.fixture.checkResultByFile("after_rename_with_type.txt")
  }

  @Test
  fun testRenameFixtureWithType() {
    py.fixture.configureByFile("test_rename_fixture_with_type.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("new_fixture") } }
    py.fixture.checkResultByFile("after_rename_with_type.txt")
  }

  @Test
  fun testRenameParametrizeFirstParameter() {
    py.fixture.configureByFile("test_rename_parametrize_first_param.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("lst_1") } }
    py.fixture.checkResultByFile("after_rename_parametrize_first_param.txt")
  }

  @Test
  fun testRenameParametrizeSecondParameter() {
    py.fixture.configureByFile("test_rename_parametrize_second_param.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("lst_2") } }
    py.fixture.checkResultByFile("after_rename_parametrize_second_param.txt")
  }

  @Test
  fun testRenameParametrizeThirdParameter() {
    py.fixture.configureByFile("test_rename_parametrize_third_param.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("result") } }
    py.fixture.checkResultByFile("after_rename_parametrize_third_param.txt")
  }

  @Test
  fun testRenameParametrizeFunctionBody() {
    py.fixture.configureByFile("test_rename_parametrize_function_body.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("lst_2") } }
    py.fixture.checkResultByFile("after_rename_parametrize_function_body.txt")
  }

  @Test
  fun testRenameMultipleParametrizationFirstParam() {
    py.fixture.configureByFile("test_rename_multiple_parametrization_first_param.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("first") } }
    py.fixture.checkResultByFile("after_rename_multiple_parametrization_first_param.txt")
  }

  @Test
  fun testRenameMultipleParametrizationSecondParam() {
    py.fixture.configureByFile("test_rename_multiple_parametrization_second_param.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("second") } }
    py.fixture.checkResultByFile("after_rename_multiple_parametrization_second_param.txt")
  }

  @Test
  fun testRenamePreserveQualifiedAnnotation() {
    py.fixture.configureByFile("test_rename_preserve_qualified_annotation.py")
    timeoutRunBlocking { withContext(Dispatchers.EDT) { py.fixture.renameElementAtCaret("abc") } }
    py.fixture.checkResultByFile("after_rename_preserve_qualified_annotation.txt")
  }

  @Test
  fun testParametrizeCoversTransitiveFixture() {
    py.fixture.copyDirectoryToProject(".", ".")
    py.fixture.configureByFile("test_parametrize_transitive_fixture.py")
    py.fixture.enableInspections(PyTestParametrizedInspection::class.java)
    py.fixture.checkHighlighting(true, false, true)
  }
}
