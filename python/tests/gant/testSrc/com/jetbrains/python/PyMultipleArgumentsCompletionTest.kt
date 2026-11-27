// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeCompletion
@Layers.Functional
class PyMultipleArgumentsCompletionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testFunctionWithTwoArgs() {
    doTestVariantsContainFinished("x, y")
  }

  @Test
  fun testFunctionWithThreeArgsTwoSuggested() {
    doTestVariantsContainFinished("y, z")
  }

  @Test
  fun testSuggestArgumentsForParametersWithDefaultValue() {
    doTestVariantsContainFinished("x, y, z")
  }

  @Test
  fun testSkipArgumentsForParametersWithDefaultValue() {
    doTestVariantsContainFinished("x, y")
  }

  @Test
  fun testSkipDefaultValueIfNotFromFunctionContext() {
    doTestVariantsContainFinished("x, y")
  }

  @Test
  fun testClassConstructor() {
    doTestVariantsContainFinished("x, y, z")
  }

  @Test
  fun testClassMember() {
    doTestVariantsContainFinished("x, y, z")
  }

  @Test
  fun testArgumentParameter() {
    doTestVariantsContainFinished("bar, baz")
  }

  @Test
  fun testListComprehension() {
    doTestVariantsContainFinished("bar, baz")
  }

  @Test
  fun testOverloads() {
    doTestVariantsContain("a, b", "c, d")
  }

  @Test
  fun testSingleStarParameter() {
    doTestVariantsContainFinished("a, b=b")
  }

  @Test
  fun testSlashParameter() {
    doTestVariantsContainFinished("a, b")
  }

  @Test
  fun testSlashAndSingleStarParameter() {
    doTestVariantsContainFinished("a, b, c=c")
  }

  @Test
  fun testNotSuggestIfNotEnoughArguments() {
    doTestVariantsNotContain("x, y", "x, y, z")
  }

  @Test
  fun testNotSuggestIfNotEnoughArgumentsBeforeCaret() {
    doTestVariantsNotContain("x, y", "x, y, z")
  }

  @Test
  fun testNotSuggestIfNotEnoughArgumentsInTheScopeOfFunction() {
    doTestVariantsNotContain("x, y", "x, y, z")
  }

  @Test
  fun testNotSuggestIfNotEnoughArgumentsInTheScopeOfNestedFunction() {
    doTestVariantsNotContain("x, y", "x, y, z")
  }

  @Test
  fun testNotSuggestIfTargetOutOfScopeFunction() {
    doTestVariantsNotContain("x, y", "x, y, z")
  }

  @Test
  fun testNotSuggestIfHaveArgumentsRight() {
    doTestVariantsNotContain("y, z")
  }

  @Test
  fun testNotSuggestInKeywordArgument() {
    doTestVariantsNotContain("x, y, z", "y, z")
  }

  @Test
  fun testNotSuggestKeywordContainer() {
    doTestVariantsNotContain("x, y")
  }

  @Test
  fun testNotSuggestPositionalContainer() {
    doTestVariantsNotContain("x, y")
  }

  @Test
  fun testNotSuggestIfOnlyOneVariable() {
    assertEquals(1, doTestByTestName().count { it == "x" })
  }

  @Test
  fun testNoExceptionIfMoreArgumentsThanParameters() {
    doTestByTestName()
  }

  @Test
  fun testNoExceptionIfMoreArgumentsWithImplicitThanParameters() {
    doTestByTestName()
  }

  private fun doTestByTestName(): List<String?> {
    val testName = "multipleArgumentsCompletion/${py.getTestName(true)}"
    py.fixture.configureByFile("$testName.py")
    py.fixture.completeBasic()
    return py.fixture.lookupElementStrings!!
  }

  private fun doTestVariantsContain(vararg elements: String) = assertThat(doTestByTestName()).containsAll(elements.asList())

  private fun doTestVariantsContainFinished(element: String) {
    doTestVariantsContain(element)
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        py.fixture.lookup.currentItem = py.fixture.lookupElements?.find { it.lookupString == element }
        py.fixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
      }
    }
    py.fixture.checkResultByFile("multipleArgumentsCompletion/${py.getTestName(true)}.after.py")
  }

  private fun doTestVariantsNotContain(vararg elements: String) = assertThat(doTestByTestName()).doesNotContain(*elements)
}