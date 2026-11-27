// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/completion/dictLiteralCompletion")
@Subsystems.CodeCompletion
@Layers.Functional
class PyDictLiteralCompletionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/completion/dictLiteralCompletion/")

  @Test
  fun testEmptyLiteralsInCallExpressions() {
    assertCompletionContains("\"x\"", "\"y\"")
  }

  @Test
  fun testEmptyLiteralsInMethodCall() {
    assertCompletionContains("\"name\"", "\"age\"")
  }

  @Test
  fun testEmptyLiteralsInMethodCallWithKeywordArgument() {
    assertCompletionContains("\"name\"", "\"age\"")
  }

  @Test
  fun testEmptyLiteralsInCallExpressionsWithQuotes() {
    assertCompletionContains("x", "y")
  }

  @Test
  fun testNotEmptyLiteralsInCallExpressions() {
    assertCompletionContains("'y'")
  }

  @Test
  fun testNotEmptyLiteralsInCallExpressionsWithQuotes() {
    assertCompletionContains("y")
  }

  @Test
  fun testEmptyLiteralsInAssignments() {
    assertCompletionContains("\"x\"", "\"y\"")
  }

  @Test
  fun testEmptyLiteralsInAssignmentsWithQuotes() {
    assertCompletionContains("x", "y")
  }

  @Test
  fun testNotEmptyLiteralsInAssignments() {
    assertCompletionContains("\"y\"")
  }

  @Test
  fun testNotEmptyLiteralsInAssignmentsWithQuotes() {
    assertCompletionContains("y")
  }

  @Test
  fun testEmptyLiteralsInReturnStatements() {
    assertCompletionContains("\"x\"", "\"y\"")
  }

  @Test
  fun testEmptyLiteralsInReturnStatementsWithQuotes() {
    assertCompletionContains("x", "y")
  }

  @Test
  fun testNotEmptyLiteralsInReturnStatements() {
    assertCompletionContains("'x'")
  }

  @Test
  fun testNotEmptyLiteralsInReturnStatementsWithQuotes() {
    assertCompletionContains("x")
  }

  @Test
  fun testNotEmptyLiteralsInAssignmentsWithMultipleTargets() {
    assertCompletionContains("b")
  }

  // PY-42637
  @Test
  fun testNotEmptyLiteralsInReturnStatementsWithSeveralTypesOfQuotes() {
    assertCompletionContains("\"x\"")
  }

  // PY-42637
  @Test
  fun testNotEmptyLiteralsInReturnStatementsWithOnlySingleQuotes() {
    assertCompletionContains("'x'")
  }

  // PY-58374
  @Test
  fun testEditingKeyWithExistingValue() {
    val variants = getVariants()
    assertThat(variants).contains("coordinateX", "coordinateZ")
    assertThat(variants).doesNotContain("coordinateY")
  }

  private fun assertCompletionContains(vararg expected: String) {
    val variants = getVariants()
    assertThat(variants).containsAll(expected.asList())
  }

  private fun getVariants(): List<String> {
    py.fixture.copyDirectoryToProject(py.getTestName(false), "")
    py.fixture.configureByFile("main.py")
    py.fixture.completeBasic()
    return py.fixture.lookupElementStrings ?: emptyList()
  }

}