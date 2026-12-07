// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.TextTransferable
import org.junit.jupiter.api.Test

@TestApplication
class MarkdownHtmlPasteProviderTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun `rich text keeps its formatting`() {
    assertPasted("Text: <caret>", "Some <b>bold</b> and <i>italic</i>", "Some bold and italic", "Text: Some **bold** and *italic*<caret>")
  }

  @Test
  fun `rich text replaces the selection`() {
    assertPasted("Say <selection>hello</selection>!", "<b>hi</b>", "hi", "Say **hi**<caret>!")
  }

  @Test
  fun `rich text in a quote stays in the quote`() {
    assertPasted("> <caret>", "<p><b>one</b></p><p>two</p>", "one\n\ntwo", "> **one**\n>\n> two<caret>")
  }

  @Test
  fun `rich text in a code fence keeps the plain text`() {
    assertPasted("```\n<caret>\n```", "Some <b>bold</b>", "Some bold", "```\nSome bold<caret>\n```")
  }

  @Test
  fun `html without formatting keeps the plain text`() {
    assertPasted("<caret>", "<p>Just text</p>", "Just text", "Just text<caret>")
  }

  @Test
  fun `paste as plain text keeps the plain text`() {
    assertPasted("<caret>", "Some <b>bold</b>", "Some bold", "Some bold<caret>", IdeActions.ACTION_EDITOR_PASTE_SIMPLE)
  }

  private fun assertPasted(
    before: String,
    html: String,
    plainText: String,
    after: String,
    action: String = IdeActions.ACTION_EDITOR_PASTE
  ) {
    myFixture.configureByText("test.md", before)
    runInEdtAndWait {
      CopyPasteManager.getInstance().setContents(TextTransferable(html, plainText))
      myFixture.performEditorAction(action)
      myFixture.checkResult(after)
    }
  }
}
