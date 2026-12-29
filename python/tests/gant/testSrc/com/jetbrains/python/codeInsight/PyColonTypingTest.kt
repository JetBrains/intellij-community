// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.idea.TestFor
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-95304"])
@Subsystems.Editing
@Layers.Functional
class PyColonTypingTest : PyCodeInsightTestCase() {

  @TestFor(issues = ["PY-95304", "PY-56928"])
  @Test // junit5-skill
  fun `colon in an empty file`() = runInEdtAndWait {
    myFixture.configureByText("a.py", "")
    myFixture.type(':')
    assertTextAndCaret(":", 1)
  }

  @Test // junit5-skill
  fun `colon in an empty injected fragment`() = runInEdtAndWait {
    configureWithCaret("""
      # language=python
      x = ""
      #    └ CARET
    """)
    val caret = myFixture.caretOffset
    // The typed handler uses the injected editor only for a fragment that is already cached.
    val injected = InjectedLanguageManager.getInstance(myFixture.project).findInjectedElementAt(myFixture.file, caret)
    assertEquals("", injected?.containingFile?.text)

    myFixture.type(':')
    assertTextAndCaret("""
      # language=python
      x = ":"
    """.trimIndent(), caret + 1)
  }

  @Test // junit5-skill
  fun `colon on an empty last line does not change the line above`() = runInEdtAndWait {
    configureWithCaret("""
      if a:
          pass
          else

      #\ CARET
    """)
    myFixture.type(':')
    val expected = """
      if a:
          pass
          else
      :
    """.trimIndent()
    assertTextAndCaret(expected, expected.length)
  }

  @Test // junit5-skill
  fun `colon after else at the end of the file unindents the line`() = runInEdtAndWait {
    configureWithCaret("""
      if a:
          pass
          else
      #       └ CARET
    """)
    myFixture.type(':')
    val expected = """
      if a:
          pass
      else:
    """.trimIndent()
    assertTextAndCaret(expected, expected.length)
  }

  private fun assertTextAndCaret(@Language("Python") text: String, caretOffset: Int) {
    assertEquals(text, myFixture.editor.document.text)
    assertEquals(caretOffset, myFixture.caretOffset)
  }
}
