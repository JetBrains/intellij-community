// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.python.community.testFramework.fixme
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

// PY-40480
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/completion/literalType")
@Subsystems.CodeCompletion
@Layers.Functional
class PyLiteralTypeCompletionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/completion/literalType")

  @Test
  fun testInCallExpression() {
    doTestCompletionVariantsContains("inCallExpression.py", "\"1\"", "\"2\"", "\"foo\"", "\"5\"")
  }

  // PY-72661
  @Test
  fun testNestedParenthesisInCallExpression() {
    py.fixture.testCompletionVariants("nestedParenthesisInCallExpression.py", "abb", "bac")
  }

  @Test
  fun testInKeywordArgument() {
    doTestCompletionVariantsContains("inKeywordArgument.py", "\"3\"", "\"foo\"", "\"5\"")
  }

  // PY-72661
  @Test
  fun testNestedParenthesisInKeywordArgumentValue() {
    doTestCompletionVariantsContains("nestedParenthesisInKeywordArgumentValue.py", "\"-1\"", "\"foo\"", "\"6\"")
  }

  @Test
  fun testInSubscriptionExpression() {
    doTestCompletionVariantsContains("inSubscriptionExpression.py", "\"1\"", "\"foo\"", "\"5\"")
  }

  // PY-72661
  @Test
  fun testNestedParenthesisInSubscriptionExpression() {
    py.fixture.testCompletionVariants("nestedParenthesisInSubscriptionExpression.py", "1", "2", "foo", "5")
  }

  @Test
  fun testInAssigment() {
    doTestCompletionVariantsContains("inAssignment.py", "\"1\"", "\"3\"", "\"foo\"", "\"5\"")
  }

  // PY-72661
  @Test
  fun testNestedParenthesisInAssigment() {
    doTestCompletionVariantsContains("nestedParenthesisInAssigment.py", "\"0\"", "\"acc\"", "\"5\"")
  }

  @Test
  fun testInDoubleQuotedString() {
    py.fixture.testCompletionVariants("inDoubleQuotedString.py", "bar", "foo")
  }

  @Test
  fun testInSingleQuotedString() {
    py.fixture.testCompletionVariants("inSingleQuotedString.py", "bar", "foo")
  }

  @Test
  fun testLiteralWithSingleParameter() {
    doTestCompletionVariantsContains("literalWithSingleParameter.py", "\"zzz\"")
  }

  @Test
  fun testLiteralWithDoubleQuotedStringParameter() {
    doTestCompletionVariantsContains("literalWithDoubleQuotedStringParameter.py", "\"yyy\"")
  }

  @Test
  fun testLiteralWithSingleQuotedStringParameter() {
    doTestCompletionVariantsContains("literalWithSingleQuotedStringParameter.py", "'xxx'")
  }

  @Test
  fun testVarargs() {
    py.fixture.testCompletionVariants("varargs.py", "aa", "bbb", "zzz")
  }

  @Test
  fun testKVarargs() {
    py.fixture.testCompletionVariants("kvarargs.py", "aa", "bbb", "zzz")
  }

  @Test
  fun testNestedArgumentLists() {
    py.fixture.testCompletionVariants("nestedArgumentLists.py")
  }

  // PY-83039
  @Test
  fun testNoLiteralVariantsOnQualifiedReferenceInAssignmentValue() {
    doTestCompletionVariantsDoesNotContain("noLiteralVariantsOnQualifiedReferenceInAssignmentValue.py", "\"upper\"")
  }

  // PY-83039
  @Test
  fun testNoLiteralVariantsOnQualifiedReferenceInCallArgument() {
    doTestCompletionVariantsDoesNotContain("noLiteralVariantsOnQualifiedReferenceInCallArgument.py", "\"upper\"")
  }

  @TestFor(issues = ["PY-92770"])
  @Test
  fun testInStringComparedForEquality() {
    val variants = completionVariantsByText("""
      from typing import Literal


      def f(mode: Literal["r", "w"]) -> None:
          if mode == "<caret>":
              pass
    """.trimIndent())
    fixme<AssertionError>("PY-92770", "Expecting EmptyList:") {
      assertThat(variants).contains("r", "w")
    }
  }

  @TestFor(issues = ["PY-92770"])
  @Test
  fun testInStringComparedForInequality() {
    val variants = completionVariantsByText("""
      from typing import Literal


      def f(mode: Literal["r", "w"]) -> None:
          if mode != "<caret>":
              pass
    """.trimIndent())
    fixme<AssertionError>("PY-92770", "Expecting EmptyList:") {
      assertThat(variants).contains("r", "w")
    }
  }

  @TestFor(issues = ["PY-92770"])
  @Test
  fun testInStringOfContainerTestedForMembership() {
    val variants = completionVariantsByText("""
      from typing import Literal


      def f(mode: Literal["r", "w"]) -> None:
          if mode in ("<caret>",):
              pass
    """.trimIndent())
    fixme<AssertionError>("PY-92770", "Expecting EmptyList:") {
      assertThat(variants).contains("r", "w")
    }
  }

  @TestFor(issues = ["PY-92770"])
  @Test
  fun testInStringCasePattern() {
    val variants = completionVariantsByText("""
      from typing import Literal


      def f(mode: Literal["r", "w"]) -> None:
          match mode:
              case "<caret>":
                  pass
    """.trimIndent())
    fixme<AssertionError>("PY-92770", "Expecting EmptyList:") {
      assertThat(variants).contains("r", "w")
    }
  }

  private fun doTestCompletionVariantsContains(fileBefore: String, vararg items: String) {
    val result = py.fixture.getCompletionVariants(fileBefore)
    assertNotNull(result)
    assertThat(result!!).containsAll(items.asList())
  }

  private fun completionVariantsByText(text: String): List<String> {
    py.fixture.configureByText(PythonFileType.INSTANCE, text)
    assertNotNull(py.fixture.completeBasic())
    return py.fixture.lookupElementStrings!!
  }

  private fun doTestCompletionVariantsDoesNotContain(fileBefore: String, vararg items: String) {
    val result = py.fixture.getCompletionVariants(fileBefore)
    assertNotNull(result)
    assertThat(result!!).doesNotContain(*items)
  }
}