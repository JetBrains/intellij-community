// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.ast.impl

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndGet
import com.jetbrains.python.PyPsiElementFactory
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.ast.PyAstFunction
import com.jetbrains.python.ast.PyAstFunction.Modifier
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The modifier of a method on the AST-only PSI, as JetBrains Focus sees a file. The tests mask the stub-based factory.
 */
@Subsystems.CodeInsight
@Layers.Functional
@TestFor(classes = [PyAstPsiElementFactory::class], issues = ["PY-94504"])
class PyAstOnlyFunctionModifierTest : PyCodeInsightTestCase() {
  @Test // junit5-skill
  fun `a staticmethod decorator makes a static method without self`(@TestDisposable disposable: Disposable) {
    val method = astOnlyMethodF(disposable, """
      class C:
          @staticmethod
          def f(first):
              pass
    """.trimIndent())
    assertEquals(Modifier.STATICMETHOD, method.modifier)
    assertFalse(method.parameterList.parameters.first().isSelf)
  }

  @Test // junit5-skill
  fun `a staticmethod decorator between other decorators makes a static method without self`(@TestDisposable disposable: Disposable) {
    val method = astOnlyMethodF(disposable, """
      class C:
          @before
          @staticmethod
          @after
          def f(first):
              pass
    """.trimIndent())
    assertEquals(Modifier.STATICMETHOD, method.modifier)
    assertFalse(method.parameterList.parameters.first().isSelf)
  }

  @Test // junit5-skill
  fun `a classmethod decorator makes a class method with self`(@TestDisposable disposable: Disposable) {
    val method = astOnlyMethodF(disposable, """
      class C:
          @classmethod
          def f(cls):
              pass
    """.trimIndent())
    assertEquals(Modifier.CLASSMETHOD, method.modifier)
    assertTrue(method.parameterList.parameters.first().isSelf)
  }

  @Test // junit5-skill
  fun `a method with another decorator has no modifier and has self`(@TestDisposable disposable: Disposable) {
    val method = astOnlyMethodF(disposable, """
      class C:
          @other
          def f(self):
              pass
    """.trimIndent())
    assertNull(method.modifier)
    assertTrue(method.parameterList.parameters.first().isSelf)
  }

  private fun astOnlyMethodF(disposable: Disposable, text: String): PyAstFunction = runInEdtAndGet {
    ApplicationManager.getApplication().replaceService(PyPsiElementFactory::class.java, PyAstPsiElementFactory(), disposable)
    val file = PsiFileFactory.getInstance(myFixture.project).createFileFromText("a.py", PythonFileType.INSTANCE, text)
    assertInstanceOf(PyAstFileImpl::class.java, file)
    val method = PsiTreeUtil.findChildrenOfType(file, PyAstFunction::class.java).single { it.name == "f" }
    assertFalse(method is PyFunction)
    method
  }
}
