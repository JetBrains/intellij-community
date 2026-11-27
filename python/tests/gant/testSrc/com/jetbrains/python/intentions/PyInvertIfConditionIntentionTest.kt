// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.intentions

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyIntentionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/intentions/PyInvertIfConditionIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
class PyInvertIfConditionIntentionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val intention by pyIntentionFixture(moduleFixture)

  @Test
  fun testBrokenConditionAssignment() {
    doNegativeTest()
  }

  @Test
  fun testBrokenConditionMultiline() {
    doNegativeTest()
  }

  @Test
  fun testBrokenNoCondition() {
    doTest()
  }

  @Test
  fun testBrokenNoConditionConditional() {
    doNegativeTest()
  }

  @Test
  fun testBrokenNoConditionElse() {
    doTest()
  }

  @Test
  fun testBrokenReturns() {
    doTest()
  }

  @Test
  fun testBrokenReturnsMultiple() {
    doTest()
  }

  @Test
  fun testBrokenStatementsElse() {
    doTest()
  }

  @Test
  fun testBrokenStatementsIf() {
    doTest()
  }

  @Test
  fun testCaretElse() {
    doTest()
  }

  @Test
  fun testCaretElseStatements() {
    doNegativeTest()
  }

  @Test
  fun testCaretEof() {
    doNegativeTest()
  }

  @Test
  fun testCaretIf() {
    doTest()
  }

  @Test
  fun testCaretIfStatements() {
    doNegativeTest()
  }

  @Test
  fun testCommentsBoth() {
    doTest()
  }

  @Test
  fun testCommentsDetached() {
    doTest()
  }

  @Test
  fun testCommentsElse() {
    doTest()
  }

  @Test
  fun testCommentsIf() {
    doTest()
  }

  @Test
  fun testCommentsInlineBoth() {
    doTest()
  }

  @Test
  fun testCommentsInlineElse() {
    doTest()
  }

  @Test
  fun testCommentsInlineIf() {
    doTest()
  }

  @Test
  fun testCommentsInlineNoElse() {
    doTest()
  }

  @Test
  fun testCommentsInternal() {
    doTest()
  }

  @Test
  fun testCommentsInternalNoElseReturn() {
    doTest()
  }

  @Test
  fun testCommentsMultilineBoth() {
    doTest()
  }

  @Test
  fun testCommentsMultilineElse() {
    doTest()
  }

  @Test
  fun testCommentsMultilineIf() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseBoth() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseFollowup() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseIf() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseReturn() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseReturnBoth() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseReturnFollowup() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseReturnIf() {
    doTest()
  }

  @Test
  fun testCommentsMultilineNoElseReturnIfNoFollowup() {
    doTest()
  }

  @Test
  fun testCommentsNoElseBoth() {
    doTest()
  }

  @Test
  fun testCommentsNoElseFollowup() {
    doTest()
  }

  @Test
  fun testCommentsNoElseIf() {
    doTest()
  }

  @Test
  fun testCommentsNoElseReturn() {
    doTest()
  }

  @Test
  fun testCommentsNoElseReturnBoth() {
    doTest()
  }

  @Test
  fun testCommentsNoElseReturnFollowup() {
    doTest()
  }

  @Test
  fun testCommentsNoElseReturnIf() {
    doTest()
  }

  @Test
  fun testCommentsNoElseReturnIfNoFollowup() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionBoth() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionElse() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionIf() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionNoElseFollowup() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionNoElseIf() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionNoElseReturn() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionNoElseReturnBoth() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionNoElseReturnFollowup() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionNoElseReturnIf() {
    doTest()
  }

  @Test
  fun testCommentsNoinspectionNoElseReturnIfNoFollowup() {
    doTest()
  }

  @Test
  fun testCommentsPylintBoth() {
    doTest()
  }

  @Test
  fun testCommentsPylintElse() {
    doTest()
  }

  @Test
  fun testCommentsPylintIf() {
    doTest()
  }

  @Test
  fun testCommentsPylintInlineBoth() {
    doTest()
  }

  @Test
  fun testCommentsPylintInlineElse() {
    doTest()
  }

  @Test
  fun testCommentsPylintInlineIf() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseBoth() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseFollowup() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseIf() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseReturn() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseReturnBoth() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseReturnFollowup() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseReturnIf() {
    doTest()
  }

  @Test
  fun testCommentsPylintNoElseReturnIfNoFollowup() {
    doTest()
  }

  @Test
  fun testCommentsTypeBoth() {
    doTest()
  }

  @Test
  fun testCommentsTypeBothMixedElse() {
    doTest()
  }

  @Test
  fun testCommentsTypeBothMixedIf() {
    doTest()
  }

  @Test
  fun testCommentsTypeElse() {
    doTest()
  }

  @Test
  fun testCommentsTypeFollowup() {
    doTest()
  }

  @Test
  fun testCommentsTypeFollowupIf() {
    doTest()
  }

  @Test
  fun testCommentsTypeIf() {
    doTest()
  }

  @Test
  fun testConditionCoerced() {
    doTest()
  }

  @Test
  fun testConditionCoercedNot() {
    doTest()
  }

  @Test
  fun testConditionEq() {
    doTest()
  }

  @Test
  fun testConditionGt() {
    doTest()
  }

  @Test
  fun testConditionLt() {
    doTest()
  }

  @Test
  fun testConditionMapping() {
    doTest()
  }

  @Test
  fun testConditionMultilineContinuation() {
    doTest()
  }

  @Test
  fun testConditionMultilineExistingParens() {
    doTest()
  }

  @Test
  fun testConditionMultilineParens() {
    doTest()
  }

  @Test
  fun testConditionMultilineParensMultiple() {
    doTest()
  }

  @Test
  fun testConditionMultilineParensNegative() {
    doTest()
  }

  @Test
  fun testConditionMultiple() {
    doTest()
  }

  @Test
  fun testConditionMultipleNested() {
    doTest()
  }

  @Test
  fun testConditionMultipleTopParens() {
    doTest()
  }

  @Test
  fun testForContinueNoElseFollowup() {
    doTest()
  }

  @Test
  fun testConditional() {
    doTest()
  }

  @Test
  fun testConditionAssignment() {
    doTest()
  }

  @Test
  fun testConditionAssignmentCondition() {
    doTest()
  }

  @Test
  fun testConditionAssignmentMultiple() {
    doTest()
  }

  @Test
  fun testConditionAssignmentNegative() {
    doTest()
  }

  @Test
  fun testConditionAsync() {
    intention.runWithLanguageLevel(LanguageLevel.PYTHON37, ::doTest)
  }

  @Test
  fun testConditionChainedComparisons() {
    doTest()
  }

  @Test
  fun testGeneralChained() {
    doNegativeTest()
  }

  @Test
  fun testGeneralChainedElse() {
    doNegativeTest()
  }

  @Test
  fun testGeneralElse() {
    doTest()
  }

  @Test
  fun testGeneralNoElse() {
    doTest()
  }

  @Test
  fun testGeneralNoElseFollowup() {
    doTest()
  }

  @Test
  fun testGeneralNoElseFollowupReturn() {
    doTest()
  }

  @Test
  fun testGeneralNoElseFollowupReturnOnly() {
    doTest()
  }

  @Test
  fun testGeneralNoElseNestedReturn() {
    doTest()
  }

  @Test
  fun testGeneralNoElseNestedReturns() {
    doTest()
  }

  @Test
  fun testGeneralNoElseReturn() {
    doTest()
  }

  @Test
  fun testGeneralNoElseReturnFollowup() {
    doTest()
  }

  @Test
  fun testGeneralNoElseReturnFollowupValue() {
    doTest()
  }

  @Test
  fun testGeneralNoElseTry() {
    doTest()
  }

  @Test
  fun testModule() {
    doTest()
  }

  @Test
  fun testModuleNoElse() {
    doTest()
  }

  @Test
  fun testRaiseNoElse() {
    doTest()
  }

  @Test
  fun testRaiseNoElseFollowup() {
    doTest()
  }

  @Test
  fun testWhileBreakNoElse() {
    doTest()
  }

  @Test
  fun testWhileBreakNoElseFollowup() {
    doTest()
  }

  @Test
  fun testWhileContinueNoElse() {
    doTest()
  }

  @Test
  fun testWhileContinueNoElseFollowup() {
    doTest()
  }

  @Test
  fun testWhileContinueNoElseIf() {
    doTest()
  }

  @Test
  fun testWhileReturnIf() {
    doTest()
  }

  @Test
  fun testWhileReturnIfValue() {
    doTest()
  }

  @Test
  fun testWhileReturnNoElseFollowup() {
    doTest()
  }

  @Test
  fun testWhileReturnValueNoElseFollowup() {
    doTest()
  }

  // PY-63319
  @Test
  fun testNonChainableBinaryExpressionAsComparisonLeftOperand() {
    doTest()
  }

  private fun doTest() {
    intention.doIntentionTest(PyPsiBundle.message("INTN.invert.if.condition"))
  }

  private fun doNegativeTest() {
    intention.doNegativeTest(PyPsiBundle.message("INTN.invert.if.condition"))
  }
}