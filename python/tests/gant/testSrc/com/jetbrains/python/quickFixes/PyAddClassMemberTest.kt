// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.idea.TestFor
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.override.PyMethodMember
import com.jetbrains.python.codeInsight.override.PyOverrideImplementUtil
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.quickfix.AddFieldQuickFix
import com.jetbrains.python.inspections.quickfix.AddMethodQuickFix
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.refactoring.PyPsiRefactoringUtil
import org.junit.jupiter.api.Test

@Subsystems.Inspections
@Layers.Functional
@TestFor(
  issues = ["PY-89770"],
  classes = [PyPsiRefactoringUtil::class, AddMethodQuickFix::class, AddFieldQuickFix::class, PyOverrideImplementUtil::class],
)
class PyAddClassMemberTest : PyCodeInsightTestCase() {
  @Test
  fun `added method replaces the ellipsis body of a class`() = testQuickFix(
    """
    class A: ...

    A().foo()
    """,
    "Add method foo() to class A",
    """
    class A:
        def foo(self):
            pass

    A().foo()
    """,
  )

  @Test
  fun `added method replaces the ellipsis body on its own line`() = testQuickFix(
    """
    class A:
        ...

    A().foo()
    """,
    "Add method foo() to class A",
    """
    class A:
        def foo(self):
            pass

    A().foo()
    """,
  )

  @Test
  fun `added field replaces the pass body of a class`() = testQuickFix(
    """
    class A:
        pass

    A().foo
    """,
    "Add field 'foo' to class A",
    """
    class A:
        def __init__(self):
            self.foo = None

    A().foo
    """,
  )

  @Test
  fun `added field replaces the ellipsis body of a class`() = testQuickFix(
    """
    class A: ...

    A().foo
    """,
    "Add field 'foo' to class A",
    """
    class A:
        def __init__(self):
            self.foo = None

    A().foo
    """,
  )

  @Test
  fun `added class attribute replaces the ellipsis body of a class`() = testQuickFix(
    """
    class A: ...

    A.foo
    """,
    "Add field 'foo' to class A",
    """
    class A:
        foo = None

    A.foo
    """,
  )

  @Test
  fun `added field goes after the docstring of a class`() = testQuickFix(
    """
    class A:
        '''Doc.'''

    A().foo
    """,
    "Add field 'foo' to class A",
    """
    class A:
        '''Doc.'''

        def __init__(self):
            self.foo = None


    A().foo
    """,
  )

  @Test
  fun `overriding method replaces the ellipsis body of a class`() = runInEdtAndWait {
    configureWithCaret("""
      class A:
          def foo(self):
              pass

      class B(A): ...
      #└ CARET
      """)
    overrideAll()
    myFixture.checkResult("""
      class A:
          def foo(self):
              pass

      class B(A):
          def foo(self):
              super().foo()
      """.trimIndent(), true)
  }

  @Test
  fun `overriding methods replaces the ellipsis body before the caret`() = runInEdtAndWait {
    configureWithCaret("""
      class A:
          def foo(self):
              pass

          def bar(self):
              pass

      class B(A):
          ...
      #      └ CARET
      """)
    overrideAll()
    myFixture.checkResult("""
      class A:
          def foo(self):
              pass

          def bar(self):
              pass

      class B(A):
          def foo(self):
              super().foo()

          def bar(self):
              super().bar()
      """.trimIndent(), true)
  }

  private fun overrideAll() {
    val (base, subClass) = (myFixture.file as PyFile).topLevelClasses
    PyOverrideImplementUtil.overrideMethods(myFixture.editor, subClass, base.methods.map(::PyMethodMember), false)
  }
}
