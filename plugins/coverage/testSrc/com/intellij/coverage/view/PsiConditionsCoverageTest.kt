// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.view

import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
class PsiConditionsCoverageTest {
  companion object {
    private val projectFixture = coverageProjectFixture(CONDITIONS_PROJECT_DIR)
  }

  private val coverage by coverageIntegrationFixture(projectFixture)

  @Test
  fun `test conditions hints`(): Unit = coverage.assertHints("Conditions", true)

  @Test
  fun `test switches hints`(): Unit = coverage.assertHints("Switches", true)

  @Test
  fun `test comments and parentheses`(): Unit = coverage.assertHints("CommentsAndParentheses", true)

  @Test
  fun `test all conditions`(): Unit = coverage.assertHints("AllConditions", true)

  @Test
  fun `test line breaks`(): Unit = coverage.assertHints("LineBreaks", true)

  @Test
  fun `test jacoco conditions hints`(): Unit = coverage.assertHints("Conditions", false)

  @Test
  fun `test jacoco switches hints`(): Unit = coverage.assertHints("Switches", false)

  @Test
  fun `test jacoco comments and parentheses`(): Unit = coverage.assertHints("CommentsAndParentheses", false)

  @Test
  fun `test jacoco all conditions`(): Unit = coverage.assertHints("AllConditions", false)

  @Test
  fun `test jacoco line breaks`(): Unit = coverage.assertHints("LineBreaks", false)
}

private fun generateBoolExpressions(operators: Int): Collection<Pair<String, String>> {
  if (operators == 0) return listOf("?" to "")
  val result = LinkedHashSet<Pair<String, String>>()
  for (left in 0..<operators) {
    val right = operators - 1 - left
    val leftExpressions = generateBoolExpressions(left)
    val rightExpressions = generateBoolExpressions(right)
    for ((l, lop) in leftExpressions) {
      for ((r, rop) in rightExpressions) {
        for (op in listOf("&&", "||")) {
          val ls = wrap(lop, op, l)
          val rs = wrap(rop, op, r)
          result.add("$ls $op $rs" to op)
        }
      }
    }
  }
  return result
}

private fun wrap(topOp: String, newOp: String, expr: String) = if (topOp == "" || topOp == newOp || newOp == "||" && topOp == "&&") expr else "($expr)"

private fun main() {
  val operators = 2
  val variables = (0..operators).map { 'a' + it }.map(Char::toString).toList()
  val prefix = "void test$operators(${variables.joinToString { "boolean $it" }}) {\n  "
  generateBoolExpressions(operators)
    .map { it.first  }
    .map { expression ->
      val indices = expression.withIndex().filter { it.value == '?' }.map { it.index }
      var s = expression
      indices.forEachIndexed { i, index -> s = s.replaceRange(index..index, variables[i]) }
      s
    }
    .mapIndexed { i, e -> "int res$i = $e ? 1 : 2;" }
    .joinToString(prefix = prefix, separator = "\n  ", postfix = "\n}")
    .also { println(it) }
}
