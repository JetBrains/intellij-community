// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.intentions

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.intentions.PyConvertLambdaToFunctionIntention
import com.jetbrains.python.codeInsight.intentions.TypeAssertionIntention
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-94464"])
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
class PyTemplateIntentionTest : PyCodeInsightTestCase() {
  @TestDisposable
  lateinit var testDisposable: Disposable

  @Test
  @TestFor(classes = [PyConvertLambdaToFunctionIntention::class])
  fun `lambda preview shows the new function and its use`() = assertPreview(
    """
      print(lambda x: x + 5)
      #     └ CARET
    """,
    PyPsiBundle.message("INTN.convert.lambda.to.function"),
    """
      def function(x):
          return x + 5


      print(function)
    """,
  )

  @Test
  @TestFor(classes = [PyConvertLambdaToFunctionIntention::class])
  fun `the name typed in the lambda template also renames the use`() {
    runInEdtAndWait {
      TemplateManagerImpl.setTemplateTesting(testDisposable)
      configureWithCaret("""
        print(lambda x: x + 5)
        #     └ CARET
      """)
    }

    launch(PyPsiBundle.message("INTN.convert.lambda.to.function"))
    runInEdtAndWait {
      val nameRange = TemplateManagerImpl.getTemplateState(myFixture.editor)?.currentVariableRange
      assertEquals("def ".length, nameRange?.startOffset, "The template starts on the name of the new function")
      typeAndFinish("add_five")

      myFixture.checkResult("""
        def add_five(x):
            return x + 5


        print(add_five)
      """.trimIndent(), true)
    }
  }

  @Test
  @TestFor(classes = [TypeAssertionIntention::class])
  fun `type assertion preview shows the assertion`() = assertPreview(
    """
      def f(a):
          print(a)
      #         └ CARET
    """,
    PyPsiBundle.message("INTN.insert.assertion"),
    """
      def f(a):
          assert isinstance(a, object)
          print(a)
    """,
  )

  @Test
  @TestFor(classes = [TypeAssertionIntention::class])
  fun `the type typed in the assertion template replaces object`() {
    runInEdtAndWait {
      TemplateManagerImpl.setTemplateTesting(testDisposable)
      configureWithCaret("""
        def f(a):
            print(a)
        #         └ CARET
      """)
    }

    launch(PyPsiBundle.message("INTN.insert.assertion"))
    runInEdtAndWait {
      typeAndFinish("int")

      myFixture.checkResult("""
        def f(a):
            assert isinstance(a, int)
            print(a)
      """.trimIndent(), true)
    }
  }

  private fun assertPreview(@Language("Python") before: String, intentionText: String, @Language("Python") preview: String) {
    val text = runInEdtAndGet {
      configureWithCaret(before)
      myFixture.file.text
    }
    val action = myFixture.findSingleIntention(intentionText)

    assertEquals(preview.trimIndent(), myFixture.getIntentionPreviewText(action))
    assertEquals(text, runInEdtAndGet { myFixture.file.text })
  }

  private fun launch(intentionText: String) {
    myFixture.launchAction(myFixture.findSingleIntention(intentionText))
    runInEdtAndWait { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
  }

  private fun typeAndFinish(text: String) {
    val template = TemplateManagerImpl.getTemplateState(myFixture.editor)
    assertNotNull(template, "The template is not active")
    val range = template!!.currentVariableRange
    assertNotNull(range, "The template has no variable under edit")
    WriteCommandAction.runWriteCommandAction(myFixture.project) {
      myFixture.editor.document.replaceString(range!!.startOffset, range.endOffset, text)
    }
    template.gotoEnd(false)
  }
}
