// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndGet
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@Subsystems.Inspections
@Layers.Functional
@TestFor(
  issues = ["PY-89770"],
  classes = [PyPsiRefactoringUtil::class, AddMethodQuickFix::class, AddFieldQuickFix::class, PyOverrideImplementUtil::class],
)
class PyAddClassMemberTest : PyCodeInsightTestCase() {
  @TestDisposable
  lateinit var testDisposable: Disposable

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
  @TestFor(issues = ["PY-91146"])
  fun `the preview of an added method shows the file of the class`() {
    withCaret("""
      from mod import A

      A().foo(1)
      #   └ CARET
    """, "mod.py" to """
      class A:
          pass
    """, runActionOnEdt = false) { file ->
      val text = runInEdtAndGet { file.text }
      val preview = withInspections {
        myFixture.getIntentionPreviewText(myFixture.findSingleIntention("Add method foo() to class A"))
      }

      assertEquals("""
        class A:
            def foo(self, param):
                pass
      """.trimIndent(), preview)
      assertEquals(text, runInEdtAndGet { file.text })
      assertEquals("""
        class A:
            pass
      """.trimIndent(), fileText("mod.py"))
    }
  }

  @Test
  @TestFor(issues = ["PY-91146"])
  fun `a call on a class in another file adds a class method to that file`() {
    withCaret("""
      from mod import A

      x = 1
      A.foo(x)
      #  └ CARET
    """, "mod.py" to """
      class A:
          pass
    """, runActionOnEdt = false) { file ->
      val text = runInEdtAndGet { file.text }
      withInspections {
        myFixture.launchAction(myFixture.findSingleIntention("Add method foo() to class A"))
      }

      assertEquals(text, runInEdtAndGet { file.text })
      assertEquals("""
        class A:
            @classmethod
            def foo(cls, x):
                pass
      """.trimIndent(), fileText("mod.py"))
    }
  }

  @Test
  @TestFor(issues = ["PY-91146"])
  fun `the template of an added method starts in the editor of the class file`() {
    runInEdtAndWait { TemplateManagerImpl.setTemplateTesting(testDisposable) }
    withCaret("""
      from mod import A

      A().foo(1)
      #   └ CARET
    """, "mod.py" to """
      class A:
          pass
    """, runActionOnEdt = false) {
      withInspections {
        myFixture.launchAction(myFixture.findSingleIntention("Add method foo() to class A"))
      }
      runInEdtAndWait {
        val editorManager = FileEditorManager.getInstance(myFixture.project)
        val classEditor = editorManager.selectedTextEditor ?: error("No editor is selected")
        val classFile = checkNotNull(classEditor.virtualFile)
        try {
          assertEquals("mod.py", classFile.name)
          assertNull(TemplateManagerImpl.getTemplateState(myFixture.editor))
          val templateState = TemplateManagerImpl.getTemplateState(classEditor) ?: error("The template did not start")
          templateState.gotoEnd(false)
        }
        finally {
          editorManager.closeFile(classFile)
        }
      }
      assertEquals("""
        class A:
            def foo(self, param):
                pass
      """.trimIndent(), fileText("mod.py"))
    }
  }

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

  private fun fileText(fileName: String): String = runInEdtAndGet {
    myFixture.psiManager.findFile(myFixture.findFileInTempDir(fileName))!!.text
  }

  private fun overrideAll() {
    val (base, subClass) = (myFixture.file as PyFile).topLevelClasses
    PyOverrideImplementUtil.overrideMethods(myFixture.editor, subClass, base.methods.map(::PyMethodMember), false)
  }
}
