// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.intentions

import com.intellij.idea.TestFor
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModDisplayMessage
import com.intellij.modcommand.ModHighlight
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.intentions.ImportFromToImportIntention
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-94464"], classes = [ImportFromToImportIntention::class])
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
class PyImportFromToImportIntentionTest : PyCodeInsightTestCase() {
  @Test
  fun `the imported names get the module as qualifier`() {
    myFixture.addFileToProject("mod.py", """
      def f(): ...
      def g(): ...
    """.trimIndent())
    assertResult(
      """
        from mod import f, g
        #    └ CARET

        f()
        g()
      """,
      PyPsiBundle.message("INTN.convert.to.plain.import", "mod"),
      """
        import mod

        mod.f()
        mod.g()
      """,
    )
  }

  @Test
  fun `an alias is replaced by the imported name`() {
    myFixture.addFileToProject("mod.py", "def f(): ...")
    assertResult(
      """
        from mod import f as h
        #    └ CARET

        h()
      """,
      PyPsiBundle.message("INTN.convert.to.plain.import", "mod"),
      """
        import mod

        mod.f()
      """,
    )
  }

  @Test
  fun `names of a star import get the module as qualifier`() {
    myFixture.addFileToProject("mod.py", "def f(): ...")
    assertResult(
      """
        from mod import *
        #    └ CARET

        f()
      """,
      PyPsiBundle.message("INTN.convert.to.plain.import", "mod"),
      """
        import mod

        mod.f()
      """,
    )
  }

  @Test
  fun `a relative import keeps its level`() {
    myFixture.addFileToProject("pkg/__init__.py", "")
    myFixture.addFileToProject("pkg/mod.py", "def f(): ...")
    myFixture.addFileToProject("pkg/main.py", """
      from .mod import f

      f()
    """.trimIndent())
    myFixture.configureFromTempProjectFile("pkg/main.py")
    runInEdtAndWait { myFixture.editor.caretModel.moveToOffset(myFixture.file.text.indexOf("mod")) }

    launch(PyPsiBundle.message("INTN.convert.to.from.import", ".", "mod"))

    myFixture.checkResult("""
      from . import mod

      mod.f()
    """.trimIndent(), true)
  }

  @Test
  fun `the preview shows the qualified names`() {
    myFixture.addFileToProject("mod.py", "def f(): ...")
    val text = runInEdtAndGet {
      configureWithCaret("""
        from mod import f
        #    └ CARET

        f()
      """)
      myFixture.file.text
    }

    val preview = myFixture.getIntentionPreviewText(myFixture.findSingleIntention(PyPsiBundle.message("INTN.convert.to.plain.import", "mod")))

    assertEquals("""
      import mod

      mod.f()
    """.trimIndent(), preview)
    assertEquals(text, runInEdtAndGet { myFixture.file.text })
  }

  @Test
  fun `a local definition of the module name stops the conversion`() {
    myFixture.addFileToProject("mod.py", "def f(): ...")
    val text = runInEdtAndGet {
      configureWithCaret("""
        from mod import f
        #    └ CARET

        def g():
            mod = 1
            return f()
      """)
      myFixture.file.text
    }
    val action = myFixture.findSingleIntention(PyPsiBundle.message("INTN.convert.to.plain.import", "mod")).asModCommandAction()!!

    val commands = ReadAction.computeBlocking<List<*>, Throwable> {
      action.perform(ActionContext.from(myFixture.editor, myFixture.file)).unpack()
    }

    val highlight = commands.filterIsInstance<ModHighlight>().single()
    assertEquals(listOf("mod"), highlight.highlights().map { text.substring(it.range().startOffset, it.range().endOffset) })
    val message = commands.filterIsInstance<ModDisplayMessage>().single()
    assertEquals(PyPsiBundle.message("INTN.convert.import.qualify.name.obscured", "mod"), message.messageText())
    assertEquals(2, commands.size)
    assertEquals(text, runInEdtAndGet { myFixture.file.text })
  }

  private fun assertResult(@Language("Python") before: String, intentionText: String, @Language("Python") after: String) {
    runInEdtAndWait { configureWithCaret(before) }
    launch(intentionText)
    myFixture.checkResult(after.trimIndent(), true)
  }

  private fun launch(intentionText: String) {
    myFixture.launchAction(myFixture.findSingleIntention(intentionText))
    runInEdtAndWait { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
  }
}
