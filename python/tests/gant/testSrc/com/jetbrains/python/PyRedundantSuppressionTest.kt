// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.RedundantSuppressInspection
import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.fixtures.PyCodeInsightTestCase.TestInspections
import com.jetbrains.python.inspections.PyInspectionsSuppressor
import com.jetbrains.python.inspections.PyStatementEffectInspection
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-45308"], classes = [PyInspectionsSuppressor::class])
@TestInspections(enableInspections = [RedundantSuppressInspection::class])
@Subsystems.Inspections
@Layers.Functional
class PyRedundantSuppressionTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(
    PyUnusedLocalVariableInspection::class.java,
    PyStatementEffectInspection::class.java,
  )

  @Test
  fun `suppressions that mute nothing are reported`() = test("""
    # noinspection PyUnusedLocal
    #              ^^^^^^^^^^^^^ WARNING Redundant suppression
    def f():
        return 1


    def g(a):
        # noinspection PyUnusedLocal
        #              ^^^^^^^^^^^^^ WARNING Redundant suppression
        return a


    # noinspection PyUnusedLocal,PyStatementEffect
    #                            ^^^^^^^^^^^^^^^^^ WARNING Redundant suppression
    def h():
        x = 1
    """)

  @Test
  fun `suppression that mutes a warning is not reported`() = test("""
    # noinspection PyUnusedLocal
    def f():
        x = 1
    """)

  @Test
  fun `redundant suppression of a function is removed`() = testQuickFix(
    """
    # noinspection PyUnusedLocal
    def f():
        return 1
    """,
    "Remove 'PyUnusedLocal' suppression",
    """
    def f():
        return 1
    """,
  )

  @Test
  fun `redundant suppression of a statement is removed`() = testQuickFix(
    """
    def f(a):
        # noinspection PyUnusedLocal
        return a
    """,
    "Remove 'PyUnusedLocal' suppression",
    """
    def f(a):
        return a
    """,
  )

  @Test
  fun `only the redundant id of a suppression is removed`() = testQuickFix(
    """
    # noinspection PyUnusedLocal,PyStatementEffect
    def f():
        x = 1
    """,
    "Remove 'PyStatementEffect' suppression",
    """
    # noinspection PyUnusedLocal
    def f():
        x = 1
    """,
  )
}
