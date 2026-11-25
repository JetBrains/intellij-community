// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.codeInsight.controlflow.PyDataFlow
import com.jetbrains.python.codeInsight.controlflow.Reachability
import com.jetbrains.python.codeInsight.controlflow.getReachabilityForInspection
import com.jetbrains.python.codeInsight.controlflow.isUnreachableByControlFlow
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyNumericLiteralExpression
import com.jetbrains.python.psi.PyRaiseStatement
import com.jetbrains.python.psi.PyStatement
import com.jetbrains.python.psi.PyStatementList
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The reachability that the inspections read for each element: an element of an unreachable statement is unreachable, and
 * the first terminating statement of an unreachable block stays reachable.
 */
@Subsystems.Inspections
@Components.Inspection
@Layers.Functional
@TestFor(classes = [PyDataFlow::class])
class PyInspectionReachabilityTest : PyCodeInsightTestCase() {

  @Test
  fun `an element of an unreachable statement is unreachable`() {
    val file = myFixture.configureByText("a.py", CODE)
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(myFixture.project, file)
      assertEquals(Reachability.REACHABLE, reachabilityOf<PyRaiseStatement>("raise TypeError(x)", context))
      assertEquals(Reachability.REACHABLE, reachabilityOf<PyCallExpression>("TypeError(x)", context))
      assertEquals(Reachability.UNREACHABLE, reachabilityOf<PyAssignmentStatement>("after_if = 2", context))
      assertEquals(Reachability.UNREACHABLE, reachabilityOf<PyTargetExpression>("after_if", context))
      assertEquals(Reachability.UNREACHABLE, reachabilityOf<PyNumericLiteralExpression>("2", context))
    }
  }

  @Test
  fun `a statement of a function that an unreachable statement defines is unreachable`() {
    val file = myFixture.configureByText("a.py", CODE)
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(myFixture.project, file)
      assertEquals(Reachability.UNREACHABLE, reachabilityOf<PyAssignmentStatement>("inner_value = 3", context))
      assertEquals(Reachability.UNREACHABLE, reachabilityOf<PyTargetExpression>("inner_value", context))
    }
  }

  @Test
  fun `the first terminating statement of an unreachable block is reachable`() {
    val file = myFixture.configureByText("a.py", CODE)
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(myFixture.project, file)
      assertTrue(myFixture.findElementByText("raise ValueError(value)", PyRaiseStatement::class.java).isUnreachableByControlFlow(context))
      assertEquals(Reachability.REACHABLE, reachabilityOf<PyRaiseStatement>("raise ValueError(value)", context))
      assertEquals(Reachability.REACHABLE, reachabilityOf<PyCallExpression>("ValueError(value)", context))
      assertEquals(Reachability.UNREACHABLE, reachabilityOf<PyAssignmentStatement>("after_raise = 4", context))
    }
  }

  @Test
  @TestFor(issues = ["PY-92759"])
  fun `the reachability of every element keeps one entry for each statement`() {
    val file = myFixture.configureByText("a.py", """
      def branches(x):
          if isinstance(x, int):
              return 1
          else:
              raise TypeError(x)
          after_if = [x + 1 for x in range(2)]
    """.trimIndent())
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(myFixture.project, file)
      val elements = PsiTreeUtil.collectElementsOfType(file, PyElement::class.java)
      val statements = elements.count { it is PyStatement || it is PyStatementList }
      val counts = PyCodeInsightCounters.countOnCurrentThread {
        // As PyReachableElementVisitor asks it
        elements.forEach { it.getReachabilityForInspection(context) }
      }
      assertEquals(statements.toLong(), counts.getValue(Counter.REACHABILITY_ENTRIES), "elements=${elements.size}")
    }
  }

  @Test
  @TestFor(issues = ["PY-92759"])
  fun `a function that an unreachable statement defines builds no control flow`() {
    val file = myFixture.configureByText("a.py", """
      def nested():
          return
          def inner():
              inner_value = 3
    """.trimIndent())
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(myFixture.project, file)
      val elements = PsiTreeUtil.collectElementsOfType(file, PyElement::class.java)
      val counts = PyCodeInsightCounters.countOnCurrentThread {
        elements.forEach { it.getReachabilityForInspection(context) }
      }
      // The file and `nested`
      assertEquals(2L, counts.getValue(Counter.CFG_BUILDS))
    }
  }

  private inline fun <reified T : PyElement> reachabilityOf(text: String, context: TypeEvalContext): Reachability {
    return myFixture.findElementByText(text, T::class.java).getReachabilityForInspection(context)
  }

  private companion object {
    private val CODE = """
      def branches(x):
          if isinstance(x, int):
              return 1
          else:
              raise TypeError(x)
          after_if = 2

      def nested():
          return
          def inner():
              inner_value = 3

      def narrowed(value: int):
          if isinstance(value, str):
              raise ValueError(value)
              after_raise = 4
    """.trimIndent()
  }
}
