// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.MarkdownTestingUtil
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font

@TestApplication
class MarkdownLivePreviewInlineTest : MarkdownLivePreviewTestBase() {
  @Test
  fun testMarkupIsHiddenWhileTheCaretIsElsewhere(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Some **bold**, *italic* and `code` here<caret>")
    assertEquals("Some bold, italic and code here", visibleText())
    assertTrue(concealedLivePreviewRegions(myFixture.editor).none { FoldingKeys.PLACEHOLDER_ATTRIBUTES.isIn(it) })
  }

  @Test
  fun testCodeSpanBackgroundStartsAfterTheHiddenBacktick(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("a `x    y` b<caret>")
    val editor = myFixture.editor
    editor.settings.isCaretRowShown = false
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.CODE_SPAN, TextAttributes(null, Color.RED, null, null, Font.PLAIN))

    val image = MarkdownTestingUtil.paintEditor(editor)
    val content = editor.offsetToXY(3)
    val y = content.y + editor.lineHeight / 2

    assertEquals(Color.RED.rgb, image.getRGB(editor.offsetToXY(5).x, y), "A space inside the span must have the code background")
    assertTrue(Color.RED.rgb != image.getRGB(content.x - 2, y), "The space before the hidden backtick must keep the editor background")
  }

  @Test
  fun testInlineLinkShowsOnlyItsTitle(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Read [the docs](https://example.org) today<caret>")
    assertEquals("Read the docs today", visibleText())
  }

  @Test
  fun testAutolinksShowOnlyTheirTarget(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("See <https://example.org> or mail <team@example.org> here<caret>\n\ntail")
    assertEquals("See https://example.org or mail team@example.org here\n\ntail", visibleText())
  }

  @Test
  fun testCaretOnTheElementRevealsItsMarkers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some **bold** text"
    configure(content)
    moveCaretTo(content.length)
    assertEquals(listOf("**", "**"), concealed())

    // Immediately after the closing `**`, which is the element's end offset.
    moveCaretTo(content.indexOf(" text"))
    assertThat(concealed()).isEmpty()
    assertEquals(content, visibleText())
  }

  @Test
  fun testHighlightMarkersAreHiddenAndRevealedByTheCaret(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some ==marked== text"
    configure(content)
    moveCaretTo(content.length)
    assertEquals(listOf("==", "=="), concealed())
    assertEquals("Some marked text", visibleText())

    moveCaretTo(content.indexOf("marked") + 2)
    assertThat(concealed()).isEmpty()
    assertEquals(content, visibleText())
  }

  /**
   * The load-bearing test: touching counts at both ends, so no concealing region may ever sit under or next
   * to a caret. Everything else in the design leans on this.
   */
  @Test
  fun testEveryCaretOffsetAroundAnElement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure("$content<caret>")
    val elementEnd = content.indexOf(" x")
    for (offset in 0..content.length) {
      moveCaretTo(offset)
      if (offset <= elementEnd) {
        assertThat(concealed()).describedAs("Caret at $offset touches the element and must reveal it").isEmpty()
      }
      else {
        assertEquals(listOf("**", "**"), concealed(), "Caret at $offset is outside the element, which must stay hidden")
      }
    }
  }

  @Test
  fun testNestedElementRevealsItsAncestor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold *and italic* here**"
    configure(content)
    moveCaretTo(content.indexOf("and"))
    assertThat(concealed()).describedAs("A caret in the inner element must reveal the outer one too").isEmpty()
  }

  @Test
  fun testSelectionOverAnElementRevealsIt(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "a **bold** b **more** c"
    configure(content)
    select(0, content.indexOf(" b"))
    assertEquals(listOf("**", "**"), concealed(), "Only the selected element is revealed")
  }

  @Test
  fun testSelectionEndpointsAreNotDropped(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "a **bold** b"
    configure(content)
    val start = content.indexOf("**")
    val end = start + "**bold**".length
    select(start, end)
    assertTrue(myFixture.editor.selectionModel.hasSelection(), "The selection must survive reconciliation")
    assertEquals(start, myFixture.editor.selectionModel.selectionStart)
    assertEquals(end, myFixture.editor.selectionModel.selectionEnd)
  }

  @Test
  fun testMultipleCaretsRevealOnlyWhatTheyTouch(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**one** and *two* and ~~three~~ tail"
    configure(content)
    val editor = myFixture.editor
    editor.caretModel.caretsAndSelections = listOf(
      com.intellij.openapi.editor.CaretState(editor.offsetToLogicalPosition(content.indexOf("two")), null, null),
      com.intellij.openapi.editor.CaretState(editor.offsetToLogicalPosition(content.length), null, null),
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("**", "**", "~~", "~~"), concealed(), "Only the element under a caret is revealed")
  }

  @Test
  fun testConcealingDoesNotChangeTheDocument(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some **bold** and [docs](https://example.org)<caret>"
    configure(content)
    assertFalse(concealed().isEmpty())
    myFixture.checkResult(content.removeSuffix("<caret>"))
  }
}
