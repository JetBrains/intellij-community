// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.quickfix.PyRemoveParameterQuickFix
import com.jetbrains.python.inspections.unusedLocal.PyUnusedParameterInspection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Subsystems.QuickFixes
@Layers.Functional
@TestFor(issues = ["PY-88147"], classes = [PyRemoveParameterQuickFix::class])
@PyCodeInsightTestCase.TestInspections(enableInspections = [PyUnusedParameterInspection::class])
class PyRemoveParameterQuickFixUsagesTest : PyCodeInsightTestCase() {
  @Test
  fun `the preview shows the removed argument of a call in another file`() {
    withCaret("""
      def f(a, b):
      #        └ CARET
          return a
    """, "mod.py" to """
      from aaa import f

      f(1, 2)
    """, runActionOnEdt = false) { file ->
      val text = runReadActionBlocking { file.text }
      val preview = withInspections {
        myFixture.getIntentionPreviewText(myFixture.findSingleIntention("Remove parameter"))
      }

      assertEquals("""
        def f(a):
            return a
        ----------
        from aaa import f

        f(1)
      """.trimIndent(), preview)
      assertEquals(text, runReadActionBlocking { file.text })
      assertEquals("""
        from aaa import f

        f(1, 2)
      """.trimIndent(), fileText("mod.py"))
    }
  }

  @Test
  fun `the fix removes the positional and the keyword arguments of calls in another file`() {
    withCaret("""
      def f(a, b):
      #        └ CARET
          return a
    """, "mod.py" to """
      from aaa import f

      f(1, 2)
      f(1, b=2)
      f(b=2, a=1)
    """, runActionOnEdt = false) { _ ->
      withInspections {
        myFixture.launchAction(myFixture.findSingleIntention("Remove parameter"))
      }

      myFixture.checkResult("""
        def f(a):
            return a
      """.trimIndent())
      assertEquals("""
        from aaa import f

        f(1)
        f(1)
        f(a=1)
      """.trimIndent(), fileText("mod.py"))
    }
  }

  @Test
  fun `the fix removes the argument that contains another removed argument`() = testQuickFix(
    """
    def f(a, b):
        return a


    f(1, f(1, 2))
    """,
    "Remove parameter",
    """
    def f(a):
        return a


    f(1)
    """,
  )

  @Test
  fun `the fix for a constructor that overrides a base constructor removes the parameter`() = testQuickFix(
    """
    class A:
        def __init__(self, x):
            self.x = x


    class B(A):
        def __init__(self, x, y):
            super().__init__(x)
    """,
    "Remove parameter",
    """
    class A:
        def __init__(self, x):
            self.x = x


    class B(A):
        def __init__(self, x):
            super().__init__(x)
    """,
  )

  @Test
  fun `the fix removes the argument of a method call`() = testQuickFix(
    """
    class A:
        def m(self, a, b):
            return a


    A().m(1, 2)
    """,
    "Remove parameter",
    """
    class A:
        def m(self, a):
            return a


    A().m(1)
    """,
  )

  @Test
  fun `the fix removes the argument of a method call on a union receiver once`() = testQuickFix(
    """
    class A:
        def m(self, a, b):
            return a


    class B(A):
        pass


    def g(x: A | B):
        x.m(1, 2)
    """,
    "Remove parameter",
    """
    class A:
        def m(self, a):
            return a


    class B(A):
        pass


    def g(x: A | B):
        x.m(1)
    """,
  )

  @Test
  fun `the fix removes the arguments of constructor calls`() = testQuickFix(
    """
    class A:
        def __init__(self, x, y):
            self.x = x


    class B(A):
        def __init__(self):
            A.__init__(self, 1, 2)


    A(1, 2)
    """,
    "Remove parameter",
    """
    class A:
        def __init__(self, x):
            self.x = x


    class B(A):
        def __init__(self):
            A.__init__(self, 1)


    A(1)
    """,
  )

  private fun fileText(fileName: String): String = runReadActionBlocking {
    myFixture.psiManager.findFile(myFixture.findFileInTempDir(fileName))!!.text
  }
}
