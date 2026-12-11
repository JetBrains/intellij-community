// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.intentions

import com.intellij.idea.TestFor
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.intentions.ConvertFormatOperatorToMethodIntention
import com.jetbrains.python.codeInsight.intentions.ConvertVariadicParamIntention
import com.jetbrains.python.codeInsight.intentions.PyConvertMethodToPropertyIntention
import com.jetbrains.python.codeInsight.intentions.PyConvertStaticMethodToFunctionIntention
import com.jetbrains.python.codeInsight.intentions.PySplitIfIntention
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-94464"])
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
class PyModCommandIntentionTest : PyCodeInsightTestCase() {
  @Test
  @TestFor(classes = [PySplitIfIntention::class])
  fun `split if preview shows the nested if statements`() = assertPreview(
    """
      if a and b:
      #  └ CARET
          pass
    """,
    PyPsiBundle.message("INTN.split.if"),
    """
      if a:
          if b:
              pass
    """,
  )

  @Test
  @TestFor(classes = [ConvertFormatOperatorToMethodIntention::class])
  fun `format operator preview shows the format call`() = assertPreview(
    """
      s = "%s and %d" % ("a", 1)
      #     └ CARET
    """,
    PyPsiBundle.message("INTN.replace.with.method"),
    """
      s = "{} and {:d}".format("a", 1)
    """,
  )

  @Test
  @TestFor(classes = [ConvertVariadicParamIntention::class])
  fun `variadic parameter preview shows the keyword parameter`() = assertPreview(
    """
      def f(**kwargs):
      #       └ CARET
          return kwargs["foo"]
    """,
    PyPsiBundle.message("INTN.convert.variadic.param"),
    """
      def f(foo, **kwargs):
          return foo
    """,
  )

  @Test
  @TestFor(classes = [PyConvertStaticMethodToFunctionIntention::class])
  fun `static method preview shows the function after the class`() = assertPreview(
    """
      class A:
          @staticmethod
          def m(x):
          #   └ CARET
              return x


      A.m(1)
    """,
    PyPsiBundle.message("INTN.convert.static.method.to.function"),
    """
      class A:
          pass


      def m(x):
          return x


      m(1)
    """,
  )

  @Test
  @TestFor(classes = [PyConvertStaticMethodToFunctionIntention::class])
  fun `static method conversion removes the qualifier of a usage in another file`() {
    val usage = myFixture.addFileToProject("usage.py", """
      from mod import A

      A.m(1)
    """.trimIndent())
    runInEdtAndWait {
      configureWithCaret("""
        class A:
            @staticmethod
            def m(x):
            #   └ CARET
                return x
      """, fileName = "mod.py")
    }

    launch(PyPsiBundle.message("INTN.convert.static.method.to.function"))

    myFixture.checkResult("""
      class A:
          pass


      def m(x):
          return x
    """.trimIndent(), true)
    assertEquals("""
      from mod import A

      m(1)
    """.trimIndent(), runInEdtAndGet { usage.text })
  }

  @Test
  @TestFor(classes = [PyConvertMethodToPropertyIntention::class])
  fun `method conversion turns a call in another file into an attribute access`() {
    val usage = myFixture.addFileToProject("usage.py", """
      from mod import A

      print(A().m())
    """.trimIndent())
    runInEdtAndWait {
      configureWithCaret("""
        class A:
            def m(self):
            #   └ CARET
                return 1
      """, fileName = "mod.py")
    }

    launch(PyPsiBundle.message("INTN.convert.method.to.property"))

    myFixture.checkResult("""
      class A:
          @property
          def m(self):
              return 1
    """.trimIndent(), true)
    assertEquals("""
      from mod import A

      print(A().m)
    """.trimIndent(), runInEdtAndGet { usage.text })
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
}
