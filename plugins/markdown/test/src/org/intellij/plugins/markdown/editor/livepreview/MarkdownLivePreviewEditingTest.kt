// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
class MarkdownLivePreviewEditingTest : MarkdownLivePreviewTestBase() {
  @Test
  fun testSelectingEverythingRevealsEverything(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some **bold** and `code`"
    configure(content)
    select(0, content.length)
    assertThat(concealed()).describedAs("Text cannot be selected while it is still hidden").isEmpty()
    assertEquals(content, myFixture.editor.selectionModel.selectedText)
  }

  @Test
  fun testBackspacePastAnElementDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure(content)
    moveCaretTo(content.length - 1)
    assertEquals(listOf("**", "**"), concealed())
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("**bold**x")
  }

  @Test
  fun testBackspaceInsideAnElementDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure(content)
    moveCaretTo("**bold".length)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("**bol** x")
  }

  @Test
  fun testBackspaceAfterAutolinkDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("<https://example.org>")
  }

  @Test
  fun testBackspaceAfterEmphasisDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("*italic*")
  }

  @Test
  fun testBackspaceAfterStrongEmphasisDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("**bold**")
  }

  @Test
  fun testBackspaceAfterCodeSpanDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("`code`")
  }

  @Test
  fun testBackspaceAfterInlineLinkDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("[link](https://example.org)")
  }

  @Test
  fun testBackspaceAfterStrikethroughDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("~~deleted~~")
  }

  @Test
  fun testBackspaceAfterHighlightDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("==marked==")
  }

  @Test
  fun testBackspaceAfterThematicBreakDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("---")
  }

  @Test
  fun testBackspaceAfterHeadingDeletesOneCharacterAtATime(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# Header\n<caret>")
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("# Header<caret>")
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("# Heade<caret>")
  }

  @Test
  fun testBackspaceAfterImageDoesNotDeleteTheImage(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val image = "![logo](image.png)"
    val content = "`KotlinClass`\n\n$image\n"
    configureProjectFile("$content<caret>")
    val inlay = waitForImageInlay()

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)

    myFixture.checkResult(content.dropLast(1))
    assertEquals(content.length - 1, myFixture.editor.caretModel.offset)
    highlight()
    waitForCurrentSpecs()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("`", "`"), concealed(), "The caret at the end of the image line reveals the source")
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testDeleteAfterAnElementDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure(content)
    moveCaretTo(content.indexOf(" x"))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
    myFixture.checkResult("**bold**x")
  }

  private suspend fun assertBackspaceAfterElement(element: String) {
    val content = "$element\n"
    configure("$content<caret>")

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)

    myFixture.checkResult(element)
    assertEquals(element.length, myFixture.editor.caretModel.offset)
  }
}
