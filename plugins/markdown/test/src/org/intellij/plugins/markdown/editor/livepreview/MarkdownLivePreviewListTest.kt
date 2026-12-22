// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewCodePaddingInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.SoftWrapModelImpl
import com.intellij.openapi.editor.impl.softwrap.SoftWrapDrawingType
import com.intellij.openapi.editor.markup.EffectType
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertNothingLogged
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorMouseFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.MarkdownTestingUtil
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font

@TestApplication
class MarkdownLivePreviewListTest : MarkdownLivePreviewTestBase() {
  @Test
  fun testUnorderedListMarkersUseDepthPlaceholders(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = """
      |- one
      |  * two
      |    + three
      |      - four
      |
      |tail
    """.trimMargin()
    configure("$content<caret>")
    assertEquals("• one\n  ◦ two\n    ▪ three\n      • four\n\ntail", visibleText())
    assertEquals(listOf("-" to "•", "*" to "◦", "+" to "▪", "-" to "•"), concealedWithPlaceholders())
  }

  @Test
  fun testCaretOnEitherListMarkerBoundaryRevealsMarker(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- item\n\ntail"
    configure("$content<caret>")
    assertEquals(listOf("-" to "•"), concealedWithPlaceholders())

    moveCaretTo(0)
    assertThat(concealed()).isEmpty()
    moveCaretTo(content.length)
    assertEquals(listOf("-"), concealed())
    moveCaretTo(1)
    assertThat(concealed()).isEmpty()
    moveCaretTo(2)
    assertEquals(listOf("-"), concealed(), "The caret at the start of the item text keeps the marker")
  }

  @Test
  fun testOnlyOffsetsOnTheListMarkerRevealIt(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for ([prefix, marker] in listOf("  - " to "-", "  - [ ] " to "- [ ]", "  1. [x] " to "[x]")) {
      val line = "${prefix}item text  "
      val content = "$line\n\ntail"
      configure("$content<caret>")
      assertNothingLogged {
        val markerStart = line.indexOf(marker)
        for (offset in 0..line.length) {
          moveCaretTo(offset)
          if (offset in markerStart..markerStart + marker.length) {
            assertThat(concealed()).describedAs("The caret at $offset must reveal $prefix").isEmpty()
            assertThat(checkboxes()).isEmpty()
          }
          else {
            assertEquals(listOf(marker), concealed(), "The caret at $offset must keep $prefix")
            assertEquals(marker != "-", checkboxes().isNotEmpty())
          }
          moveCaretTo(content.length)
          assertEquals(1, concealed().size)
        }
      }
    }
  }

  @Test
  fun testContinuationAndNestedListLinesDoNotRevealTheirParent(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for (marker in listOf("-", "- [ ]")) {
      val content = "$marker parent\n  continuation\n  $marker child\n\ntail"
      configure("$content<caret>")
      moveCaretTo(content.indexOf("continuation"))
      assertEquals(listOf(marker, marker), concealed())
      moveCaretTo(content.indexOf("  $marker child") + 2)
      assertEquals(listOf(marker), concealed())
      assertEquals(0, concealedRanges(myFixture.editor).single().first.startOffset)
      moveCaretTo(content.indexOf("child") + 2)
      assertEquals(listOf(marker, marker), concealed())
      moveCaretTo(content.indexOf("parent") + 2)
      assertEquals(listOf(marker, marker), concealed())
    }
  }

  @Test
  fun testSoftWrappedListTextKeepsItsMarkerConcealed(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for (marker in listOf("-", "- [ ]")) {
      val content = "$marker a long item that wraps over several visual lines\n\ntail"
      configure("$content<caret>")
      EditorTestUtil.configureSoftWraps(myFixture.editor, 15)
      moveCaretTo(content.indexOf("visual"))
      assertTrue(myFixture.editor.caretModel.visualPosition.line > 0)
      assertEquals(listOf(marker), concealed())
      assertEquals(marker != "-", checkboxes().isNotEmpty())
    }
  }

  @Test
  fun testListLinesGetIndentInlaysByDepthAndParagraphsDoNot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- one\n  * two\n    + three\n- four\n\ntail"
    configure("$content<caret>")
    val document = myFixture.editor.document
    val inlays = listIndentInlays()
    assertEquals((0..3).map { document.getLineStartOffset(it) }, inlays.map { it.offset })
    assertTrue(inlays[0].widthInPixels > 0)
    assertTrue(inlays[1].widthInPixels > inlays[0].widthInPixels)
    assertEquals(inlays[1].widthInPixels - inlays[0].widthInPixels, inlays[2].widthInPixels - inlays[1].widthInPixels)
    assertEquals(inlays[0].widthInPixels, inlays[3].widthInPixels)
    assertEquals(listOf("-", "*", "+", "-"), concealed())
  }

  @Test
  fun testCaretAtANestedLineStartKeepsItsIndentInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- one\n  * two\n\ntail"
    configure("$content<caret>")
    val lineStart = content.indexOf("  * two")
    val inlay = listIndentInlays().single { it.offset == lineStart }

    moveCaretTo(lineStart)
    assertEquals(listOf("-", "*"), concealed())
    assertSame(inlay, listIndentInlays().single { it.offset == lineStart })

    moveCaretTo(lineStart + 2)
    assertEquals(listOf("-"), concealed())
    assertSame(inlay, listIndentInlays().single { it.offset == lineStart })
    assertTrue(inlay.isValid)
  }

  @Test
  fun testSoftWrappedListItemContinuationStartsUnderTheItemText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- bullet item that wraps over several visual lines\n\n" +
                  "2. ordered item that wraps over several visual lines\n\n" +
                  "- [ ] task item that wraps over several visual lines\n\n" +
                  "- parent\n  - nested item that wraps over several visual lines\n\n" +
                  "> - quoted item that wraps over several visual lines\n\n" +
                  "> blockquote item that wraps over several visual lines\n\n" +
                  "> [!NOTE]\n> alert item that wraps over several visual lines\n\n" +
                  "plain item that wraps over several visual lines\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val softWrapModel = editor.softWrapModel as SoftWrapModelImpl
    softWrapModel.applianceManager.setWidthProvider { 200 }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 200, 1000)
    softWrapModel.applianceManager.recalculateIfNecessary("test")
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    assertEquals(0, softWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.AFTER_SOFT_WRAP))
    for (item in listOf("bullet", "ordered", "task", "nested", "quoted", "blockquote", "alert", "plain")) {
      val textStart = content.indexOf("$item item")
      val softWrap = softWrapModel.getSoftWrapsForRange(textStart + 1, content.indexOf('\n', textStart)).first()
      assertEquals(editor.offsetToXY(textStart).x, editor.offsetToXY(softWrap.start, true, false).x, item)
    }
  }

  @Test
  fun testSoftWrappedBlockQuoteContinuationStartsUnderTheQuoteText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> quote text that wraps over several visual lines\n\n" +
                  "> > nested quote text that wraps over several visual lines\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val softWrapModel = editor.softWrapModel as SoftWrapModelImpl
    softWrapModel.applianceManager.setWidthProvider { 200 }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 200, 1000)
    softWrapModel.applianceManager.recalculateIfNecessary("test")
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    for (quote in listOf("quote", "nested quote")) {
      val textStart = content.indexOf("$quote text")
      val softWrap = softWrapModel.getSoftWrapsForRange(textStart + 1, content.indexOf('\n', textStart)).first()
      assertEquals(editor.offsetToXY(textStart).x, editor.offsetToXY(softWrap.start, true, false).x, quote)
    }
  }

  @Test
  fun testSoftWrappedCodeLineStartsUnderTheCodeText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "```bash\ntop code line that wraps over several visual lines\n```\n\n" +
                  "- item\n\n  ```bash\n  listed code line that wraps over several visual lines\n  ```\n\n" +
                  "> ```bash\n> quoted code line that wraps over several visual lines\n> ```\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val softWrapModel = editor.softWrapModel as SoftWrapModelImpl
    softWrapModel.applianceManager.setWidthProvider { 200 }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 200, 1000)
    softWrapModel.applianceManager.recalculateIfNecessary("test")
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    for (code in listOf("top", "listed", "quoted")) {
      val codeStart = content.indexOf("$code code")
      assertThat(editor.inlayModel.getInlineElementsInRange(codeStart, codeStart, MarkdownLivePreviewCodePaddingInlayRenderer::class.java))
        .describedAs("The $code code line has a padding").isNotEmpty()
      val softWrap = softWrapModel.getSoftWrapsForRange(codeStart + 1, content.indexOf('\n', codeStart)).first()
      assertEquals(editor.offsetToXY(codeStart, true, false).x, editor.offsetToXY(softWrap.start, true, false).x, code)
    }
  }

  @Test
  fun testSelectionAndMultipleCaretsRevealListMarkers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- first\n- [ ] second\n- third\n\ntail"
    configure("$content<caret>")
    val second = content.indexOf("second")
    select(second, second + 2)
    assertEquals(listOf("-", "- [ ]", "-"), concealed(), "A selection in the item text keeps every marker")
    select(content.indexOf("- [ ]"), second + 2)
    assertEquals(listOf("-", "-"), concealed())
    val editor = myFixture.editor
    editor.caretModel.addCaret(editor.offsetToVisualPosition(0))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("-"), concealed())
  }

  @Test
  fun testCheckboxClickAreaFollowsTheFontSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] first\n-\t[x] second\n1. [X] third\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    assertEquals(listOf(false, true, true), checkboxes().map { it.checked })
    for (fontSize in listOf(editor.colorsScheme.editorFontSize, editor.colorsScheme.editorFontSize + 4)) {
      editor.fontSize = fontSize
      moveCaretTo(content.length)
      for (checkbox in checkboxes()) {
        val checked = checkbox.checked
        clickCheckbox(checkbox, editor.lineHeight * 3 / 4 - 2)
        assertNotEquals(checked, checkbox.checked, "A click at the right edge of the checkbox at ${checkbox.startOffset} must toggle it")
      }
    }
  }

  @Test
  fun testCollapsedFoldHidesBulletsAndCheckboxes(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n- item\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    val list = editor.foldingModel.getFoldRegion(0, content.indexOf("\n\n"))!!
    val markers = checkboxes() + bulletMarkers()
    assertEquals(2, markers.size)
    assertThat(markers.map { paintedBounds(it) }).doesNotContainNull()

    editor.foldingModel.runBatchFoldingOperation { list.isExpanded = false }
    assertThat(markers.map { paintedBounds(it) }).containsOnlyNulls()
    clickCheckbox(markers.first())
    myFixture.checkResult(content)
  }

  @Test
  fun testCheckboxClicksPreserveCaretsSelectionAndConcealment(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail text"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    select(content.indexOf("tail"), content.length)
    val carets = editor.caretModel.allCarets.map { Triple(it.offset, it.selectionStart, it.selectionEnd) }
    val scroll = editor.scrollingModel.verticalScrollOffset
    val checkbox = checkboxes().single()

    clickCheckbox(checkbox)
    myFixture.checkResult(content.replace("[ ]", "[x]"))
    assertTrue(checkbox.checked, "The click must change the checkbox before highlighting")
    waitForDocument(content.replace("[ ]", "[x]"))
    assertTrue(checkboxes().single().checked)
    assertEquals(carets, editor.caretModel.allCarets.map { Triple(it.offset, it.selectionStart, it.selectionEnd) })
    assertEquals(scroll, editor.scrollingModel.verticalScrollOffset)
    assertSame(checkbox, checkboxes().single())

    clickCheckbox(checkbox)
    myFixture.checkResult(content)
    assertFalse(checkbox.checked, "The second click must also change the checkbox immediately")
    waitForDocument(content)
    assertFalse(checkboxes().single().checked)
    assertEquals(carets, editor.caretModel.allCarets.map { Triple(it.offset, it.selectionStart, it.selectionEnd) })
    assertSame(checkbox, checkboxes().single())
  }

  @Test
  fun testCheckboxToggleIsOneUndoableEdit(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [X] task\n\ntail"
    configure("$content<caret>")
    clickCheckbox(checkboxes().single())
    waitForDocument(content.replace("[X]", "[ ]"))
    myFixture.performEditorAction(IdeActions.ACTION_UNDO)
    assertTrue(checkboxes().single().checked, "Undo must update the checkbox before highlighting")
    waitForDocument(content)
    myFixture.performEditorAction(IdeActions.ACTION_REDO)
    assertFalse(checkboxes().single().checked, "Redo must update the checkbox before highlighting")
    waitForDocument(content.replace("[X]", "[ ]"))
  }

  @Test
  fun testRapidCheckboxClicksDoNotWaitForHighlighting(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] first\n- [ ] second\n\ntail"
    configure("$content<caret>")
    val [first, second] = checkboxes()
    clickCheckbox(first)
    assertTrue(first.checked)
    clickCheckbox(first)
    assertFalse(first.checked)
    clickCheckbox(second)
    assertTrue(second.checked)
    myFixture.checkResult(content.replace("[ ] second", "[x] second"))
    myFixture.performEditorAction(IdeActions.ACTION_UNDO)
    assertFalse(second.checked)
    myFixture.checkResult(content)
  }

  @Test
  fun testCheckboxSurvivesAnEditBeforeItsRange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "start\n\n- [ ] task\n\ntail"
    configure("$content<caret>")
    val checkbox = checkboxes().single()
    val offset = checkbox.startOffset

    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.insertString(0, "prefix\n")
    }
    highlight()
    waitForCurrentSpecs()

    assertSame(checkbox, checkboxes().single())
    assertEquals(offset + "prefix\n".length, checkbox.startOffset)
    clickCheckbox(checkbox)
    waitForDocument("prefix\n${content.replace("[ ]", "[x]")}")
    assertTrue(checkbox.checked)
  }

  @Test
  fun testCheckboxReleaseOutsideCancelsTheClick(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val start = editor.offsetToXY(checkboxes().single().startOffset, true, false)
    val caret = editor.caretModel.offset
    EditorMouseFixture(editor).pressAtXY(start.x + 2, start.y + editor.lineHeight / 2).dragTo(2, 0).release()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    myFixture.checkResult(content)
    assertEquals(caret, editor.caretModel.offset)
  }

  @Test
  fun testReadOnlyCheckboxClickDoesNotEditOrReveal(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    editor.document.setReadOnly(true)
    try {
      clickCheckbox(checkboxes().single())
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      myFixture.checkResult(content)
      assertEquals(content.length, editor.caretModel.offset)
      assertEquals(listOf("- [ ]"), concealed())
    }
    finally {
      editor.document.setReadOnly(false)
    }
  }

  @Test
  fun testCheckboxClickUsesItsMovedRangeBeforeHighlighting(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] first\n- [ ] second\n\ntail"
    configure("$content<caret>")
    val checkbox = checkboxes().first()
    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.insertString(0, "- [ ] new\n")
    }
    clickCheckbox(checkbox)
    assertTrue(checkbox.checked)
    myFixture.checkResult("- [ ] new\n${content.replace("[ ] first", "[x] first")}")
  }

  @Test
  fun testCheckboxSourceRemainsEditableAndPreviewCanBeDisabled(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail"
    configure("$content<caret>")
    moveCaretTo(content.indexOf(']'))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult(content.replace("[ ]", "[]"))
    highlight()
    waitForCurrentSpecs()
    assertThat(checkboxes()).isEmpty()

    configure("$content<caret>")
    myFixture.editor.setLivePreviewEnabledness(false, configuration)
    highlight()
    waitForConcealed(emptyList())
    assertThat(checkboxes()).isEmpty()
  }

  @Test
  fun testIndentingMarkerReplacesItsStalePlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- parent\n- child\n\ntail"
    configure("$content<caret>")
    assertEquals(listOf("-" to "•", "-" to "•"), concealedWithPlaceholders())
    val staleChildMarker = bulletMarkers()[1]

    val childText = content.indexOf("child")
    select(childText + 1, childText + 2)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_INDENT_SELECTION)
    highlight()
    waitForCurrentSpecs()
    myFixture.editor.selectionModel.removeSelection()
    moveCaretTo(myFixture.editor.document.textLength)

    assertEquals(listOf("-" to "•", "-" to "◦"), concealedWithPlaceholders())
    assertNotSame(staleChildMarker, bulletMarkers()[1])
  }

  @Test
  fun testTabAndShiftTabUpdateTheBulletWithoutHighlightingPass(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- parent\n- child\n\ntail")
    val steps = listOf(
      IdeActions.ACTION_EDITOR_TAB to listOf("-" to "•", "-" to "◦"),
      IdeActions.ACTION_EDITOR_TAB to listOf("-" to "•"),
      IdeActions.ACTION_EDITOR_UNINDENT_SELECTION to listOf("-" to "•", "-" to "◦"),
      IdeActions.ACTION_EDITOR_UNINDENT_SELECTION to listOf("-" to "•", "-" to "•"),
    )
    for ((action, expected) in steps) {
      moveCaretTo(myFixture.editor.document.text.indexOf("child"))
      myFixture.performEditorAction(action)
      waitForCurrentSpecs()
      moveCaretTo(myFixture.editor.document.textLength)
      assertEquals(expected, concealedWithPlaceholders(), action)
    }
  }

  @Test
  fun testRapidActionsPublishTheLastState(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- parent\n- child\n\ntail")
    moveCaretTo(myFixture.editor.document.text.indexOf("child"))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_TAB)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_TAB)
    waitForCurrentSpecs()
    moveCaretTo(myFixture.editor.document.textLength)
    assertEquals(listOf("-" to "•", "-" to "◦"), concealedWithPlaceholders())
  }

  @Test
  fun testEnterAndBackspaceUpdateTheBulletsWithoutHighlightingPass(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- parent\n\ntail")
    moveCaretTo("- par".length)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
    waitForCurrentSpecs()
    moveCaretTo(myFixture.editor.document.textLength)
    assertEquals("- par\n- ent\n\ntail", myFixture.editor.document.text)
    assertEquals(listOf("-" to "•", "-" to "•"), concealedWithPlaceholders())

    moveCaretTo(myFixture.editor.document.text.indexOf("ent"))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    waitForCurrentSpecs()
    moveCaretTo(myFixture.editor.document.textLength)
    assertEquals("- par\nent\n\ntail", myFixture.editor.document.text)
    assertEquals(listOf("-" to "•"), concealedWithPlaceholders())
  }

  @Test
  fun testRevealingListMarkerKeepsTheTextInPlace(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val lines = listOf(
      "- item" to "-", "* item" to "*", "+ item" to "+", "- parent\n  - item" to "-",
      "- [ ] task" to "- [ ]", "- [x] task" to "- [x]", "-\t[x] task" to "-\t[x]", "1. [X] task" to "[X]", "> - item" to "-",
    )
    for ([content, marker] in lines) {
      configure("$content\n\ntail<caret>")
      val editor = myFixture.editor
      editor.colorsScheme.editorFontName = Font.SANS_SERIF
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      val markerStart = content.lastIndexOf(marker)
      val textStart = content.lastIndexOf(content.substringAfterLast(' '))
      fun markerConcealed() = concealedRanges(editor).any { it.first == TextRange(markerStart, markerStart + marker.length) }
      assertTrue(markerConcealed(), content)
      val concealedX = editor.offsetToXY(textStart).x

      moveCaretTo(markerStart)
      assertFalse(markerConcealed(), content)
      assertEquals(concealedX, editor.offsetToXY(textStart).x, "Revealing '$content' must keep the text in place")

      moveCaretTo(editor.document.textLength)
      assertTrue(markerConcealed(), content)
      assertEquals(concealedX, editor.offsetToXY(textStart).x, "Concealing '$content' must keep the text in place")
    }
  }

  @Test
  fun testBulletTakesTheListMarkerColor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- item\n\ntail<caret>")
    val editor = myFixture.editor
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.LIST_MARKER, TextAttributes(Color.BLUE, null, null, null, Font.PLAIN))
    editor.colorsScheme.setAttributes(EditorColors.FOLDED_TEXT_ATTRIBUTES, TextAttributes(Color.RED, null, Color.RED, EffectType.BOXED, Font.PLAIN))
    val marker = bulletMarkers().single()
    val start = editor.offsetToXY(marker.startOffset, true, false)
    val end = editor.offsetToXY(marker.endOffset)

    val image = MarkdownTestingUtil.paintEditor(editor)
    val pixels = (start.x until end.x).flatMap { x -> (start.y until start.y + editor.lineHeight).map { y -> image.getRGB(x, y) } }
    assertTrue(Color.BLUE.rgb in pixels, "The bullet must use the list marker color")
    val left = (0 until start.x).flatMap { x -> (start.y until start.y + editor.lineHeight).map { y -> image.getRGB(x, y) } }
    assertFalse(Color.BLUE.rgb in left, "The bullet must start at the marker")
    assertFalse(Color.RED.rgb in pixels, "The bullet must have no color and no border of the folded text")
  }

  private val RangeHighlighter.checked: Boolean
    get() = document.charsSequence[endOffset - 2].lowercaseChar() == 'x'

  private fun clickCheckbox(checkbox: RangeHighlighter, x: Int = 2) {
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val start = editor.offsetToXY(checkbox.startOffset, true, false)
    EditorMouseFixture(editor).clickAtXY(start.x + x, start.y + editor.lineHeight / 2)
  }

  private suspend fun waitForDocument(expected: String) {
    PlatformTestUtil.waitWithEventsDispatching("The checkbox edit was not applied", { myFixture.editor.document.text == expected }, 10)
    highlight()
    waitForCurrentSpecs()
  }
}
