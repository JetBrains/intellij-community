// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.quickfix.CreateClassQuickFix
import com.jetbrains.python.inspections.quickfix.UnresolvedRefCreateFunctionQuickFix
import org.junit.jupiter.api.Test

/**
 * A reference in a doctest is in an injected fragment, and the fixes that create its declaration edit the host file.
 */
@TestFor(issues = ["PY-94463"], classes = [CreateClassQuickFix::class, UnresolvedRefCreateFunctionQuickFix::class])
@Subsystems.QuickFixes
@Components.Inspection
@Layers.Functional
class PyCreateDeclarationQuickFixTest : PyCodeInsightTestCase() {

  @Test
  fun `a class for a reference in a doctest goes before the function of the docstring`() {
    testQuickFix("""
      def f():
          '''
          >>> Fo<caret>o()
          '''
    """, "Create class 'Foo' in module aaa.py", """
      class Foo:
          pass


      def f():
          '''
          >>> Foo()
          '''
    """)
  }

  @Test
  fun `a function for a call in a doctest goes before the function of the docstring`() {
    testQuickFix("""
      def f():
          '''
          >>> my_f<caret>unc(1)
          '''
    """, "Create function 'my_func'", """
      def my_func(param):
          pass


      def f():
          '''
          >>> my_func(1)
          '''
    """)
  }
}
