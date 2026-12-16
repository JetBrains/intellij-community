// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener
import com.intellij.openapi.editor.impl.EditorDocumentPriorities
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.EditorModelFixture
import com.intellij.openapi.editor.impl.EditorModelFixture.Companion.SURROGATE_PAIR
import com.intellij.openapi.editor.impl.EditorModelFixture.Companion.TEST_CHAR_WIDTH
import com.intellij.openapi.editor.impl.EditorModelFixture.Companion.TEST_DESCENT
import com.intellij.openapi.editor.impl.EditorModelFixture.Companion.TEST_LINE_HEIGHT
import com.intellij.openapi.editor.impl.editorModelFixture
import com.intellij.openapi.util.Disposer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.MockFontLayoutService
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.function.IntToDoubleFunction

/**
 * Gives the number of letters `i` on the last line of [NARROW_LAST_LINE_TEXT].
 */
private const val NARROW_LETTERS = 12

/**
 * The text of the width tests. The caret is on the first line, so the editor estimates the width of the other lines.
 */
private val NARROW_LAST_LINE_TEXT = "<caret>aaaa\nbbbb\ncccc\n" + "i".repeat(NARROW_LETTERS)

/**
 * The width of the last line of [NARROW_LAST_LINE_TEXT] that the editor estimates from the widest letter.
 */
private const val ESTIMATED_WIDTH = NARROW_LETTERS * TEST_CHAR_WIDTH

/**
 * The width of the last line of [NARROW_LAST_LINE_TEXT] after its layout. A letter `i` is half as wide as the other letters.
 */
private const val EXACT_WIDTH = ESTIMATED_WIDTH / 2

/**
 * The width of a letter `w`. The editor estimates a line from the width of the letter `W`.
 * A letter `w` is wider than `W`, so the editor estimates a line of letters `w` too small.
 */
private const val WIDE_LETTER_WIDTH = 2 * TEST_CHAR_WIDTH

/**
 * The visible width at which the soft wraps keep 8 chars on a line, as [EditorTestUtil.configureSoftWraps] computes it.
 */
private const val SOFT_WRAP_WIDTH_FOR_8_CHARS = (8 + 1) * 10 + 1

/**
 * The width of the custom fold region of the soft wrap test. It is more than the width of each text line, also before the soft wraps.
 */
private const val CUSTOM_FOLD_REGION_WIDTH = 200

@TestApplication
internal class EditorSizeManagerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by editorModelFixture(codeInsightModuleFixture(projectFixture))

  @Test
  fun `a layout of a line replaces its estimated width`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    assertEquals(ESTIMATED_WIDTH, preferredWidth())

    layOutLastLine()

    assertEquals(EXACT_WIDTH, preferredWidth())
  }

  @Test
  fun `a layout in a sticky line paint of an editor without resized text replaces the estimated width`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    assertEquals(ESTIMATED_WIDTH, preferredWidth())
    val editorImpl = editor as EditorImpl
    editorImpl.isStickyLinePainting = true
    try {
      layOutLastLine()
    } finally {
      editorImpl.isStickyLinePainting = false
    }

    assertEquals(EXACT_WIDTH, preferredWidth())
  }

  @Test
  fun `a layout of a line below a collapsed fold region replaces its estimated width`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    addCollapsedFoldRegion(7, 12, ".")
    assertEquals(ESTIMATED_WIDTH, preferredWidth())

    layOutLastLine()

    assertEquals(EXACT_WIDTH, preferredWidth())
  }

  @Test
  fun `a layout in a batch folding operation replaces the estimated width at the end of the operation`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    assertEquals(ESTIMATED_WIDTH, preferredWidth())

    runFoldingOperation {
      val region = editor.foldingModel.addFoldRegion(1, 3, ".")!!
      region.isExpanded = false
      layOutLastLine()
    }

    assertEquals(EXACT_WIDTH, preferredWidth())
  }

  /**
   * A listener between the view and the size manager lays out the last line of the new text.
   * The size manager takes the change only after that listener, so the layout must wait for the change.
   */
  @Test
  fun `a layout during a document change before the size manager takes it replaces the estimated width`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    assertEquals(ESTIMATED_WIDTH, preferredWidth())
    val listenerDisposable = Disposer.newDisposable()
    try {
      editor.document.addDocumentListener(object : PrioritizedDocumentListener {
        override fun getPriority(): Int = EditorDocumentPriorities.RANGE_MARKER

        override fun documentChanged(event: DocumentEvent) {
          layOutLastLine()
        }
      }, listenerDisposable)
      WriteCommandAction.runWriteCommandAction(project) {
        editor.document.insertString(0, "a\n")
      }
    } finally {
      Disposer.dispose(listenerDisposable)
    }

    assertEquals(EXACT_WIDTH, preferredWidth())
  }

  /**
   * A listener between the view and the size manager lays out the last line of the new text and asks for the size.
   * The size manager takes the pending layout only after it takes the change.
   */
  @Test
  fun `a size query during a document change before the size manager takes it keeps the pending layout`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    assertEquals(ESTIMATED_WIDTH, preferredWidth())
    val listenerDisposable = Disposer.newDisposable()
    try {
      editor.document.addDocumentListener(object : PrioritizedDocumentListener {
        override fun getPriority(): Int = EditorDocumentPriorities.RANGE_MARKER

        override fun documentChanged(event: DocumentEvent) {
          layOutLastLine()
          preferredWidth()
        }
      }, listenerDisposable)
      WriteCommandAction.runWriteCommandAction(project) {
        editor.document.insertString(0, "a\n")
      }
    } finally {
      Disposer.dispose(listenerDisposable)
    }

    assertEquals(EXACT_WIDTH, preferredWidth())
  }

  /**
   * A layout through an old view snapshot gives offsets of an older document text.
   * The next document change must drop it, because its offsets do not belong to the text before that change.
   */
  @Test
  fun `a pending layout of an older document text goes away at the next document change`(): Unit = fixture.runTest {
    val text = "<caret>aaaa\n" + "bbbb\n".repeat(10) + "i".repeat(NARROW_LETTERS)
    initNarrowLettersText(text)
    preferredWidth()
    val view = (editor as EditorImpl).view
    val oldText = view.publishedSnapshot.document()
    WriteCommandAction.runWriteCommandAction(project) {
      editor.document.deleteString(5, 30)
    }
    val lastLine = oldText.lineCount() - 1
    val lastLineStart = oldText.lineStartOffset(lastLine)
    view.sizeManager.textLayoutPerformed(oldText, lastLineStart, oldText.length())

    WriteCommandAction.runWriteCommandAction(project) {
      editor.document.insertString(0, "x")
    }

    assertEquals(NARROW_LETTERS * TEST_CHAR_WIDTH, preferredWidth())
  }

  @Test
  fun `too many pending layouts drop all estimated widths at once`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    assertEquals(ESTIMATED_WIDTH, preferredWidth())
    val view = (editor as EditorImpl).view
    val documentText = view.publishedSnapshot.document()

    repeat(EditorSizeManager.MAX_PENDING_LAYOUTS + 1) {
      view.sizeManager.textLayoutPerformed(documentText, 0, 4)
    }

    val state = view.sizeManager.dumpState()
    assertTrue(state.contains("estimated widths: 0,") && state.contains("pending layouts: 0,"), state)
  }

  @Test
  fun `a layout replaces the estimated width of a new line after the layouts replaced all estimated widths`(): Unit = fixture.runTest {
    initNarrowLastLineText()
    assertEquals(ESTIMATED_WIDTH, preferredWidth())
    layOutAllLines()
    assertEquals(EXACT_WIDTH, preferredWidth())

    val newLastLine = "i".repeat(NARROW_LETTERS + 2)
    WriteCommandAction.runWriteCommandAction(project) {
      editor.document.insertString(editor.document.textLength, "\n" + newLastLine)
    }
    assertEquals(newLastLine.length * TEST_CHAR_WIDTH, preferredWidth())

    layOutAllLines()

    assertEquals(newLastLine.length * TEST_CHAR_WIDTH / 2, preferredWidth())
    (editor as EditorImpl).validateState()
  }

  /**
   * The caret is on the first line. The editor estimates the width of the line of letters `w` too small, and the last line is the
   * widest line. The removal of the second line makes the editor measure only the caret line, and the line of letters `w` then
   * follows the caret line. During this size query, the caret updates its state and lays out the line after the caret line.
   */
  @Test
  fun `a layout during a size query replaces an estimated width`(): Unit = fixture.runTest {
    initNarrowLettersText("<caret>aaaa\nbbbb\nwwww\ncccccc")
    assertEquals(6 * TEST_CHAR_WIDTH, preferredWidth())

    WriteCommandAction.runWriteCommandAction(project) {
      editor.document.deleteString(4, 9)
    }

    assertEquals(4 * WIDE_LETTER_WIDTH, preferredWidth())
    (editor as EditorImpl).validateState()
  }

  /**
   * Only the last line is changed, and a smaller soft wrap width makes the soft wraps recalculate at the next mapping.
   * [EditorView.runWithCachedSizeDuringInlayBatch] queries the size without this preparation.
   * The recalculation then runs during the measurement, wraps the second line, and changes the numbers of all lines.
   * The measurement still reads the old number of the changed line, which now belongs to the widest line, the custom fold region.
   */
  @Test
  fun `a soft wrap recalculation during the measurement keeps the changed lines`(): Unit = fixture.runTest {
    initText("<caret>aaaa\n" + "b".repeat(12) + "\ncc\ndd\nee")
    configureSoftWraps(20)
    addCustomFoldRegion(3, 3, CUSTOM_FOLD_REGION_WIDTH, TEST_LINE_HEIGHT)
    val editorImpl = editor as EditorImpl
    val softWrapModel = editorImpl.softWrapModel
    assertEquals(0, softWrapModel.registeredSoftWraps.size)
    assertEquals(CUSTOM_FOLD_REGION_WIDTH, preferredWidth())
    val document = editorImpl.document
    val lastLineStart = document.getLineStartOffset(4)
    editorImpl.view.invalidateRange(document.documentText, lastLineStart, lastLineStart + 1, true)
    val applianceManager = softWrapModel.applianceManager
    (applianceManager.widthProvider as EditorTestUtil.TestWidthProvider).visibleAreaWidth = SOFT_WRAP_WIDTH_FOR_8_CHARS
    applianceManager.updateAvailableArea()

    editorImpl.view.runWithCachedSizeDuringInlayBatch {
      assertEquals(1, softWrapModel.registeredSoftWraps.size)
      editorImpl.validateState()
    }
  }

  @Test
  fun `a scan of all lines measures a laid out line after the lines with a cached width`(): Unit = fixture.runTest {
    assertWidthAfterMeasurementOfFirstLineAndLayoutOfLastLine(firstLineLetters = NARROW_LETTERS, lastLineLetters = NARROW_LETTERS + 1)
  }

  @Test
  fun `a scan of all lines keeps the widest cached line before a laid out line`(): Unit = fixture.runTest {
    assertWidthAfterMeasurementOfFirstLineAndLayoutOfLastLine(firstLineLetters = NARROW_LETTERS + 1, lastLineLetters = NARROW_LETTERS)
  }

  @Test
  fun `the visual line of an offset on a known logical line with soft wraps`(): Unit = fixture.runTest {
    initText("abc def ghi\n${SURROGATE_PAIR}jk lmn opq\nrs\ntuv wxy z")
    configureSoftWraps(4)

    assertVisualLinesOfKnownLogicalLines()
  }

  @Test
  fun `the visual line of an offset on a known logical line with fold regions and soft wraps`(): Unit = fixture.runTest {
    initText("abc def\nghi\njkl mno\npqr\nstu\nvw${SURROGATE_PAIR}x yz\nyz")
    addCollapsedFoldRegion(1, 3, ".")
    addCollapsedFoldRegion(9, 14, "..")
    addCustomFoldRegion(3, 4)
    configureSoftWraps(5)

    assertVisualLinesOfKnownLogicalLines()
  }

  @Test
  fun `the visual line of an offset inside a surrogate pair after a soft wrap`(): Unit = fixture.runTest {
    initText("abcd${SURROGATE_PAIR}efgh")
    configureSoftWraps(4)
    assertNotNull(editor.softWrapModel.getSoftWrap(4))

    assertVisualLinesOfKnownLogicalLines()
  }

  private fun EditorModelFixture.initNarrowLastLineText() {
    initNarrowLettersText(NARROW_LAST_LINE_TEXT)
  }

  /**
   * Checks the width after the editor measures the first line and lays out the last line.
   * Both lines have only letters `i`, and the caret is on a line between them, so the editor estimates their widths.
   * In a right-aligned editor, [EditorImpl.offsetToXY] measures the first line and caches its width.
   * [EditorImpl.logicalToVisualPosition] lays out the last line, and the layout clears its estimated width.
   * The changed lines then include all lines. The scan reads the cached widths up to the last line, and measures the last line.
   */
  private fun EditorModelFixture.assertWidthAfterMeasurementOfFirstLineAndLayoutOfLastLine(firstLineLetters: Int, lastLineLetters: Int) {
    initNarrowLettersText("i".repeat(firstLineLetters) + "\n<caret>" + "b\n".repeat(10) + "i".repeat(lastLineLetters))
    (editor as EditorImpl).setHorizontalTextAlignment(EditorImpl.TEXT_ALIGNMENT_RIGHT)
    val widestLineLetters = maxOf(firstLineLetters, lastLineLetters)
    assertEquals(widestLineLetters * TEST_CHAR_WIDTH, preferredWidth())

    editor.offsetToXY(1)
    editor.logicalToVisualPosition(LogicalPosition(editor.document.lineCount - 1, 1))

    assertEquals(widestLineLetters * TEST_CHAR_WIDTH / 2, preferredWidth())
  }

  /**
   * Sets [text] with a font where a letter `i` is half as wide as the other letters, and a letter `w` has [WIDE_LETTER_WIDTH].
   */
  private fun EditorModelFixture.initNarrowLettersText(text: String) {
    val charWidth = IntToDoubleFunction { codePoint ->
      when (codePoint) {
        'i'.code -> TEST_CHAR_WIDTH / 2.0
        'w'.code -> WIDE_LETTER_WIDTH.toDouble()
        else -> TEST_CHAR_WIDTH.toDouble()
      }
    }
    FontLayoutService.setInstance(MockFontLayoutService(charWidth, TEST_LINE_HEIGHT, TEST_DESCENT))
    initText(text)
    editor.settings.additionalColumnsCount = 0
    editor.settings.additionalLinesCount = 0
  }

  private fun EditorModelFixture.layOutLastLine() {
    val document = editor.document
    editor.offsetToXY(document.getLineStartOffset(document.lineCount - 1) + 1)
  }

  private fun EditorModelFixture.layOutAllLines() {
    val document = editor.document
    for (line in 0 until document.lineCount) {
      editor.offsetToXY(document.getLineStartOffset(line) + 1)
    }
  }

  private fun EditorModelFixture.preferredWidth(): Int {
    return editor.contentComponent.preferredSize.width
  }

  private fun EditorModelFixture.assertVisualLinesOfKnownLogicalLines() {
    val view = (editor as EditorImpl).view
    val document = editor.document
    for (line in 0 until document.lineCount) {
      for (offset in document.getLineStartOffset(line)..document.getLineEndOffset(line)) {
        for (beforeSoftWrap in listOf(false, true)) {
          val expected = view.offsetToVisualLine(offset, beforeSoftWrap)
          val actual = view.offsetToVisualLine(offset, line, beforeSoftWrap)
          assertEquals(expected, actual) {
            "offset $offset, logical line $line, before soft wrap $beforeSoftWrap"
          }
        }
      }
    }
  }
}
