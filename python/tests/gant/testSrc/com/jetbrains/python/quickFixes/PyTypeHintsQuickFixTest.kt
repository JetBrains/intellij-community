// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyTypeHintsInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.pyQuickFixFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyTypeHintsQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyTypeHintsQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  // PY-16853
  @Test
  fun testParenthesesAndTyping() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with square brackets", LanguageLevel.PYTHON35)
  }

  // PY-16853
  @Test
  fun testParenthesesAndTypingNoArguments() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with square brackets", LanguageLevel.PYTHON35)
  }

  // PY-16853
  @Test
  fun testParenthesesAndCustom() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with square brackets", LanguageLevel.PYTHON35)
  }

  // PY-16853
  @Test
  fun testParenthesesAndCustomNoArguments() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with square brackets", LanguageLevel.PYTHON35)
  }

  // PY-16853
  @Test
  fun testParenthesesAndCustomTarget() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with square brackets", LanguageLevel.PYTHON35)
  }

  // PY-28243
  @Test
  fun testTypeVarAndTargetName() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with the target name")
  }

  // PY-28249
  @Test
  fun testInstanceCheckOnCallable() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove generic parameters")
  }

  // PY-28249
  @Test
  fun testInstanceCheckOnCustom() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove generic parameters")
  }

  // PY-28249
  @Test
  fun testInstanceCheckOnReference() {
    quickFix.fixture.enableInspections(PyTypeHintsInspection::class.java)
    quickFix.fixture.configureByFile("${quickFix.getTestName(true)}.py")
    quickFix.fixture.checkHighlighting(true, false, false)

    assertThat(quickFix.fixture.filterAvailableIntentions("Remove generic parameters")).isEmpty()
  }

  // PY-28249
  @Test
  fun testInstanceCheckOnOperandReference() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove generic parameters")
  }

  // PY-20530
  @Test
  fun testCallableMoreThanTwoElements() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Surround with square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testCallableTwoElements() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Surround with square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testCallableTwoElementsTupleAsFirst() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testCallableTwoElementsParenthesizedAsFirst() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testSelfInAnnotation() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with the type name", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testSelfInTypeComment() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Replace with the type name")
  }

  // PY-20530
  @Test
  fun testFunctionAnnotationAndTypeComment() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove function annotations", LanguageLevel.PYTHON35)
  }

  // PY-20530
  @Test
  fun testOneElementListAsTypingMemberParameter() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testMultipleElementListAsTypingMemberParameter() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testOneElementListInTupleAsTypingMemberParameter() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testMultipleElementListInTupleAsTypingMemberParameter() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java, "Remove square brackets", LanguageLevel.PYTHON37)
  }

  // PY-20530
  @Test
  fun testReferenceToListAsTypingMemberParameter() {
    quickFix.runWithLanguageLevel(
      LanguageLevel.PYTHON37,
      {
        quickFix.fixture.enableInspections(PyTypeHintsInspection::class.java)
        quickFix.fixture.configureByFile("${quickFix.getTestName(true)}.py")
        quickFix.fixture.checkHighlighting(true, false, false)

        assertThat(quickFix.fixture.filterAvailableIntentions("Remove square brackets")).isEmpty()
      }
    )
  }

  // PY-20530
  @Test
  fun testReferenceToListInTupleAsTypingMemberParameter() {
    quickFix.runWithLanguageLevel(
      LanguageLevel.PYTHON37,
      {
        quickFix.fixture.enableInspections(PyTypeHintsInspection::class.java)
        quickFix.fixture.configureByFile("${quickFix.getTestName(true)}.py")
        quickFix.fixture.checkHighlighting(true, false, false)

        assertThat(quickFix.fixture.filterAvailableIntentions("Remove square brackets")).isEmpty()
      }
    )
  }

  // PY-42418
  @Test
  fun testReplacingParameterizedBuiltinWithItsTypingAliasBefore39() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java,"Replace with typing alias", LanguageLevel.PYTHON38)
  }

  // PY-42418
  @Test
  fun testBatchReplacingParameterizedBuiltinsWithTheirTypingAliasesBefore39() {
    quickFix.doQuickFixTest(PyTypeHintsInspection::class.java,
                   "Fix all 'Invalid type hints definitions and usages' problems in file",
                   LanguageLevel.PYTHON38)
  }
}
