// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.LineExtensionInfo
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.actions.EditorActionUtil
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.caret.model.CaretRectangle
import com.intellij.openapi.editor.markup.FontSizeEm
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.LineMarkerRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import javax.swing.Icon
import kotlin.math.roundToInt
import kotlin.random.Random

private const val TEXT = "a\nb\nc"
private const val RESIZED_LINE_START = 2
private const val RESIZED_LINE_END = 3
private const val EM = 2f
private const val IMAGE_WIDTH = 200
private const val LARGER_EM = 3f
private const val JOINED_TEXT = "a\nbb\ncc\nd"
private const val JOINED_FIRST_LINE_START = 2
private const val JOINED_FIRST_LINE_END = 4
private const val JOINED_SECOND_LINE_START = 5
private const val JOINED_SECOND_LINE_END = 7
private val SCROLL_TEXT = "a\nb\n" + "line\n".repeat(60)
private val WRAPPED_TEXT = (0 until 30).joinToString("\n") { "word$it alpha beta gamma delta" }
private const val SOFT_WRAP_CHAR_WIDTH = 10 // the character width of the soft wraps that EditorTestUtil.configureSoftWraps sets
private const val SCROLL_LINE = 20
private val CARET_ROW_COLOR = Color(0x10, 0xC0, 0x20)
private val BOX_COLOR = Color(0xC0, 0x20, 0x90)
private val BORDER_COLOR = Color(0x20, 0x40, 0xD0)
private const val BOX_TEXT = "a\nbig text\nc"
private const val BOX_LINE_START = 2
private const val BOX_LINE_END = 10
private const val BOX_FOLD_START = 6

/**
 * Checks the line metrics that a font size in em of a highlighter gives the second logical line, and the line box of that tall line.
 */
@TestApplication
internal class EditorLineMetricsTest {
  @Test
  fun `a resizing highlighter makes its line taller by the extra ascent and descent`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val lineHeight = editor.lineHeight
    val boxTop = editor.visualLineToY(0) + lineHeight
    val rowTop = boxTop + expectedHeadroom(editor)
    val boxBottom = rowTop + lineHeight + expectedFootroom(editor)
    assertThat(editor.visualLineToY(1)).isEqualTo(rowTop)
    assertThat(editor.visualLineToYRange(1)).containsExactly(boxTop, boxBottom)
    assertThat(editor.visualLineToY(2)).isEqualTo(boxBottom)
    assertThat(editor.offsetToXY(RESIZED_LINE_START).y).isEqualTo(rowTop)
  }

  @Test
  fun `a resizing highlighter lays out its text at its font size in em`(): Unit = withEditor { editor ->
    val plainWidth = resizedLineWidth(editor)
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    assertThat(resizedLineWidth(editor)).isBetween(2 * plainWidth - 1, 2 * plainWidth + 1)
  }

  @Test
  fun `a font size in em in the attributes of a color scheme key has no effect`(): Unit = withEditor { editor ->
    val plainWidth = resizedLineWidth(editor)
    val key = TextAttributesKey.createTextAttributesKey("EDITOR_LINE_METRICS_TEST_RESIZED_KEY")
    val attributes = TextAttributes()
    attributes.fontSizeEm = FontSizeEm.of(EM)
    editor.colorsScheme.setAttributes(key, attributes)
    editor.markupModel.addRangeHighlighter(
      key, RESIZED_LINE_START, RESIZED_LINE_END, HighlighterLayer.ADDITIONAL_SYNTAX, HighlighterTargetArea.EXACT_RANGE,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(resizedLineWidth(editor)).isEqualTo(plainWidth)
    val top = editor.visualLineToY(0)
    assertThat(editor.visualLineToYRange(1)).containsExactly(top + editor.lineHeight, top + 2 * editor.lineHeight)
  }

  @Test
  fun `the largest font size in em of a line gives its headroom and footroom`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END, 1.2f)
    val [_, headroom, footroom] = editor.view.lineRooms.room(1)
    assertThat(headroom).isEqualTo(expectedHeadroom(editor))
    assertThat(footroom).isEqualTo(expectedFootroom(editor))
  }

  @Test
  fun `the highest layer gives the text its size, and the largest size gives the line its room`(): Unit = withEditor { editor ->
    val plainWidth = resizedLineWidth(editor)
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END, LARGER_EM)
    editor.markupModel.addRangeHighlighter(
      RESIZED_LINE_START,
      RESIZED_LINE_END,
      HighlighterLayer.ADDITIONAL_SYNTAX + 1,
      resizingAttributes(EM),
      HighlighterTargetArea.EXACT_RANGE,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(resizedLineWidth(editor)).isBetween(2 * plainWidth - 1, 2 * plainWidth + 1)
    val [_, headroom, footroom] = editor.view.lineRooms.room(1)
    assertThat(headroom).isEqualTo(expectedHeadroom(editor, LARGER_EM))
    assertThat(footroom).isEqualTo(expectedFootroom(editor, LARGER_EM))
  }

  @Test
  fun `a removed resizing highlighter restores the line height`(): Unit = withEditor { editor ->
    val highlighter = resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    highlighter.dispose()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val top = editor.visualLineToY(0)
    assertThat(editor.visualLineToYRange(1)).containsExactly(top + editor.lineHeight, top + 2 * editor.lineHeight)
  }

  @Test
  fun `the applied pending highlighter changes give a resized line its line box at once`(): Unit = withEditor { editor ->
    editor.lineMetrics.update()
    editor.markupModel.addRangeHighlighter(
      RESIZED_LINE_START,
      RESIZED_LINE_END,
      HighlighterLayer.ADDITIONAL_SYNTAX,
      resizingAttributes(),
      HighlighterTargetArea.EXACT_RANGE,
    )
    val lineHeight = editor.lineHeight
    val pendingBox = editor.visualLineToYRange(1)
    assertThat(pendingBox[1] - pendingBox[0]).isEqualTo(lineHeight)
    editor.applyPendingHighlighterChanges()
    val appliedBox = editor.visualLineToYRange(1)
    assertThat(appliedBox[1] - appliedBox[0]).isEqualTo(lineHeight + expectedHeadroom(editor) + expectedFootroom(editor))
  }

  @Test
  fun `a lines-in-range highlighter that ends at a line start makes that line tall too`(): Unit = withEditor { editor ->
    resize(editor, 0, RESIZED_LINE_START, targetArea = HighlighterTargetArea.LINES_IN_RANGE)
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
    WriteCommandAction.runWriteCommandAction(null) {
      editor.document.insertString(RESIZED_LINE_END, "x")
    }
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
    checkConsistent(editor, step = 0)
  }

  @Test
  fun `an empty and an after-line-end resizing highlighter make no line tall`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_START)
    editor.markupModel.addRangeHighlighterAndChangeAttributes(
      null,
      RESIZED_LINE_START,
      RESIZED_LINE_END,
      HighlighterLayer.ADDITIONAL_SYNTAX,
      HighlighterTargetArea.EXACT_RANGE,
      false,
    ) { highlighter ->
      highlighter.setTextAttributes(resizingAttributes())
      highlighter.isAfterEndOfLine = true
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(editor.view.lineRooms.room(1).isTallLine()).isFalse()
    editor.lineMetrics.rebuild()
    assertThat(editor.view.lineRooms.room(1).isTallLine()).isFalse()
  }

  @Test
  fun `each visual line of a soft-wrapped resized line gets the extra height`(): Unit = withEditor(
    text = "a\n" + "word ".repeat(20) + "\nc",
  ) { editor ->
    EditorTestUtil.configureSoftWraps(editor, 20)
    val lineEnd = editor.document.getLineEndOffset(1)
    resize(editor, RESIZED_LINE_START, lineEnd)
    // with soft wraps, the editor applies a font change in its next event
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val first = editor.offsetToVisualLine(RESIZED_LINE_START, false)
    val last = editor.offsetToVisualLine(lineEnd, false)
    assertThat(last).isGreaterThan(first)
    val lineBoxHeight = editor.lineHeight + expectedHeadroom(editor) + expectedFootroom(editor)
    for (visualLine in first..last) {
      val box = editor.visualLineToYRange(visualLine)
      assertThat(box[1] - box[0]).isEqualTo(lineBoxHeight)
      assertThat(editor.visualLineToY(visualLine)).isEqualTo(box[0] + expectedHeadroom(editor))
      assertThat(editor.visualLineToYRange(visualLine + 1)[0]).isEqualTo(box[1])
    }
  }

  @Test
  fun `a line inserted above moves the tall line`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    WriteCommandAction.runWriteCommandAction(null) {
      editor.document.insertString(0, "new\n")
    }
    assertThat(editor.view.lineRooms.room(1).headroom).isZero()
    assertThat(editor.view.lineRooms.room(2).headroom).isEqualTo(expectedHeadroom(editor))
  }

  @Test
  fun `a resized line in a collapsed fold region takes no extra height`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    editor.foldingModel.runBatchFoldingOperation {
      editor.foldingModel.addFoldRegion(1, RESIZED_LINE_END, "...")!!.isExpanded = false
    }
    val top = editor.visualLineToY(0)
    assertThat(editor.visualLineToYRange(1)).containsExactly(top + editor.lineHeight, top + 2 * editor.lineHeight)
  }

  @Test
  fun `a collapsed fold region at the start of a resized line keeps the extra height`(): Unit = withEditor(text = "a\nbig\nc") { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_START + 3)
    editor.foldingModel.runBatchFoldingOperation {
      editor.foldingModel.addFoldRegion(RESIZED_LINE_START, RESIZED_LINE_START + 1, "")!!.isExpanded = false
    }
    val box = editor.visualLineToYRange(1)
    assertThat(box[1] - box[0]).isEqualTo(editor.lineHeight + expectedHeadroom(editor) + expectedFootroom(editor))
  }

  @Test
  fun `a collapsed fold region that joins two tall lines gives their visual line the larger headroom and footroom`(): Unit = withEditor(
    text = JOINED_TEXT,
  ) { editor ->
    resize(editor, JOINED_FIRST_LINE_START, JOINED_FIRST_LINE_END, LARGER_EM)
    resize(editor, JOINED_SECOND_LINE_START, JOINED_SECOND_LINE_END)
    collapse(editor, JOINED_FIRST_LINE_START + 1, JOINED_SECOND_LINE_START)
    assertThat(editor.offsetToVisualLine(JOINED_SECOND_LINE_START, false)).isEqualTo(1)
    assertJoinedLineBox(editor, LARGER_EM)
  }

  @Test
  fun `a highlighter change on a shared visual line gives it the room of the other line`(): Unit = withEditor(
    text = JOINED_TEXT,
  ) { editor ->
    val larger = resize(editor, JOINED_FIRST_LINE_START, JOINED_FIRST_LINE_END, LARGER_EM)
    resize(editor, JOINED_SECOND_LINE_START, JOINED_SECOND_LINE_END)
    collapse(editor, JOINED_FIRST_LINE_START + 1, JOINED_SECOND_LINE_START)
    editor.lineMetrics.update()
    larger.dispose()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertJoinedLineBox(editor, EM)
  }

  @Test
  fun `a collapsed fold region that ends inside a resized line makes its visual line tall`(): Unit = withEditor(
    text = "a\nbb\nccc\nd",
  ) { editor ->
    resize(editor, 5, 8)
    collapse(editor, 1, 6)
    val box = editor.visualLineToYRange(0)
    assertThat(box[1] - box[0]).isEqualTo(editor.lineHeight + expectedHeadroom(editor) + expectedFootroom(editor))
    assertThat(editor.visualLineToYRange(1)[0]).isEqualTo(box[1])
  }

  @Test
  fun `a fold batch updates the tall lines without a full build`(): Unit = withEditor(text = "a\nb\nc\nd\nbig") { editor ->
    val tallLineStart = editor.document.getLineStartOffset(4)
    resize(editor, tallLineStart, tallLineStart + 3)
    editor.lineMetrics.update()
    val builds = editor.lineMetrics.getBuildCount()
    collapse(editor, 0, editor.document.getLineEndOffset(2))
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
    assertThat(editor.view.lineRooms.room(1).headroom).isZero()
    assertThat(editor.view.lineRooms.room(2).headroom).isEqualTo(expectedHeadroom(editor))
    checkConsistent(editor, step = 0)
  }

  @Test
  fun `a fold batch in a soft-wrapped editor updates the tall lines without a full build`(): Unit = withEditor(
    text = WRAPPED_TEXT,
  ) { editor ->
    EditorTestUtil.configureSoftWraps(editor, 25)
    val document = editor.document
    resize(editor, document.getLineStartOffset(20), document.getLineEndOffset(20))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    editor.lineMetrics.update()
    val builds = editor.lineMetrics.getBuildCount()
    collapse(editor, document.getLineStartOffset(2) + 3, document.getLineEndOffset(5))
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
    checkConsistent(editor, step = 0)
  }

  @Test
  fun `queries read the published rooms and build nothing`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val builds = editor.lineMetrics.getBuildCount()
    for (line in 0 until 100) {
      editor.visualLineToYRange(line % 3)
      editor.yToVisualLine(line)
    }
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
  }

  @Test
  fun `a document change and a fold change update the metrics, and the paint only reads them`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    paint(editor)
    val builds = editor.lineMetrics.getBuildCount()
    WriteCommandAction.runWriteCommandAction(null) {
      editor.document.insertString(0, "new\n")
    }
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
    assertThat(editor.view.lineRooms.room(2).headroom).isEqualTo(expectedHeadroom(editor))
    paint(editor)
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
    collapse(editor, 0, editor.document.getLineEndOffset(1))
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
    paint(editor)
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
  }

  @Test
  fun `a font style change without a font size in em keeps the metrics`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    editor.view.lineRooms.room(0)
    val builds = editor.lineMetrics.getBuildCount()
    val bold = TextAttributes(null, null, null, null, Font.BOLD)
    editor.markupModel.addRangeHighlighter(0, 1, HighlighterLayer.SYNTAX, bold, HighlighterTargetArea.EXACT_RANGE)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
  }

  @Test
  fun `a font style change without a font size in em on lines without a tall line reads no sizes`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    editor.lineMetrics.update()
    val reads = editor.lineMetrics.getFontSizeReadCount()
    val bold = TextAttributes(null, null, null, null, Font.BOLD)
    editor.markupModel.addRangeHighlighter(0, 1, HighlighterLayer.SYNTAX, bold, HighlighterTargetArea.EXACT_RANGE)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(editor.lineMetrics.getFontSizeReadCount()).isEqualTo(reads)
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
  }

  @Test
  fun `a resizing highlighter that loses its font size in em restores the line height`(): Unit = withEditor { editor ->
    val highlighter = resize(editor, RESIZED_LINE_START, RESIZED_LINE_END) as RangeHighlighterEx
    highlighter.setTextAttributes(TextAttributes(null, null, null, null, Font.BOLD))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val top = editor.visualLineToY(0)
    assertThat(editor.visualLineToYRange(1)).containsExactly(top + editor.lineHeight, top + 2 * editor.lineHeight)
  }

  @Test
  fun `a resizing highlighter joined with a font style change makes its line tall in either order`(): Unit = withEditor { editor ->
    // with soft wraps, the editor applies a font change in its next event, so the changes of one event join one request
    EditorTestUtil.configureSoftWraps(editor, 20)
    val bold = TextAttributes(null, null, null, null, Font.BOLD)
    val resizing = TextAttributes()
    resizing.fontSizeEm = FontSizeEm.of(EM)
    val lastLineStart = editor.document.getLineStartOffset(2)
    editor.markupModel.addRangeHighlighter(
      lastLineStart, lastLineStart + 1, HighlighterLayer.ADDITIONAL_SYNTAX, resizing, HighlighterTargetArea.EXACT_RANGE,
    )
    editor.markupModel.addRangeHighlighter(0, 1, HighlighterLayer.SYNTAX, bold, HighlighterTargetArea.EXACT_RANGE)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(editor.view.lineRooms.room(2).headroom).isEqualTo(expectedHeadroom(editor))
    editor.markupModel.addRangeHighlighter(0, 1, HighlighterLayer.SYNTAX, bold, HighlighterTargetArea.EXACT_RANGE)
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
  }

  @Test
  fun `outdated metrics without a change of the font sizes in em give no change`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    editor.lineMetrics.update()
    editor.lineMetrics.invalidate()
    assertThat(editor.lineMetrics.rebuild(0, 1, resizingHighlighterChanged = true)).isFalse()
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
  }

  @Test
  fun `with the font families off, a resized line keeps the regular height`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
    val disposable = Disposer.newDisposable()
    try {
      Registry.get("editor.font.families").setValue(false, disposable)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      val box = editor.visualLineToYRange(1)
      assertThat(box[1] - box[0]).isEqualTo(editor.lineHeight)
    } finally {
      Disposer.dispose(disposable)
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(editor.view.lineRooms.room(1).headroom).isEqualTo(expectedHeadroom(editor))
  }

  @Test
  fun `a change of the font render context builds the metrics again`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    paint(editor)
    val builds = editor.lineMetrics.getBuildCount()
    val graphics = BufferedImage(IMAGE_WIDTH, IMAGE_WIDTH, BufferedImage.TYPE_INT_RGB).createGraphics()
    try {
      graphics.scale(2.0, 2.0)
      graphics.clipRect(0, 0, IMAGE_WIDTH / 2, IMAGE_WIDTH / 2)
      editor.view.paint(graphics)
    } finally {
      graphics.dispose()
    }
    assertThat(editor.lineMetrics.getBuildCount()).isGreaterThan(builds)
    checkConsistent(editor, step = 0)
  }

  @Test
  fun `a new soft wrap above a tall line moves its line box without a full build`(): Unit = withEditor(text = "short\nbig") { editor ->
    EditorTestUtil.configureSoftWraps(editor, 10)
    resize(editor, 6, 9)
    val builds = editor.lineMetrics.getBuildCount()
    WriteCommandAction.runWriteCommandAction(null) {
      editor.document.insertString(5, " and a long tail")
    }
    val tallVisualLine = editor.offsetToVisualLine(editor.document.getLineStartOffset(1), false)
    assertThat(tallVisualLine).isGreaterThan(1)
    assertThat(editor.view.lineRooms.room(tallVisualLine).headroom).isEqualTo(expectedHeadroom(editor))
    assertThat(editor.view.lineRooms.room(tallVisualLine - 1).headroom).isZero()
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
  }

  @Test
  fun `an inline inlay that adds a soft wrap above a tall line moves its line box without a full build`(): Unit = withEditor(
    text = "a b c\nbig",
  ) { editor ->
    EditorTestUtil.configureSoftWraps(editor, 10)
    resize(editor, 6, 9)
    editor.lineMetrics.update()
    val builds = editor.lineMetrics.getBuildCount()
    editor.inlayModel.addInlineElement(1, WideRenderer(8 * SOFT_WRAP_CHAR_WIDTH))
    editor.lineMetrics.update()
    val tallVisualLine = editor.offsetToVisualLine(editor.document.getLineStartOffset(1), false)
    assertThat(tallVisualLine).isGreaterThan(1)
    assertThat(editor.view.lineRooms.room(tallVisualLine).headroom).isEqualTo(expectedHeadroom(editor))
    assertThat(editor.view.lineRooms.room(tallVisualLine - 1).headroom).isZero()
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
  }

  @Test
  fun `a font style change in a soft-wrapped editor updates the tall lines without a full build`(): Unit = withEditor(
    text = WRAPPED_TEXT,
  ) { editor ->
    EditorTestUtil.configureSoftWraps(editor, 25)
    val document = editor.document
    resize(editor, document.getLineStartOffset(20), document.getLineEndOffset(20))
    editor.lineMetrics.update()
    val builds = editor.lineMetrics.getBuildCount()
    val bold = TextAttributes(null, null, null, null, Font.BOLD)
    editor.markupModel.addRangeHighlighter(
      document.getLineStartOffset(2),
      document.getLineEndOffset(2),
      HighlighterLayer.SYNTAX,
      bold,
      HighlighterTargetArea.EXACT_RANGE,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    editor.lineMetrics.update()
    assertThat(editor.lineMetrics.getBuildCount()).isEqualTo(builds)
    checkConsistent(editor, step = 0)
  }

  @Test
  fun `a sticky line lays out its text in the regular size`(): Unit = withEditor { editor ->
    val plainWidth = resizedLineWidth(editor)
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val resizedWidth = resizedLineWidth(editor)
    assertThat(resizedWidth).isGreaterThan(plainWidth)
    assertThat(stickyLineWidth(editor)).isEqualTo(plainWidth)
    assertThat(resizedLineWidth(editor)).isEqualTo(resizedWidth)
  }

  @Test
  fun `a sticky line follows a document change after its first layout`(): Unit = withEditor { editor ->
    val plainWidth = resizedLineWidth(editor)
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    assertThat(stickyLineWidth(editor)).isEqualTo(plainWidth)
    val insertion = "new\n"
    WriteCommandAction.runWriteCommandAction(null) {
      editor.document.insertString(0, insertion)
    }
    assertThat(stickyLineWidth(editor, shift = insertion.length)).isEqualTo(plainWidth)
  }

  @Test
  fun `a point in the headroom or the footroom maps to the tall line`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val box = editor.visualLineToYRange(1)
    assertThat(editor.yToVisualLine(box[0])).isEqualTo(1)
    assertThat(editor.yToVisualLine(box[1] - 1)).isEqualTo(1)
    assertThat(editor.yToVisualLine(box[1])).isEqualTo(2)
    assertThat(editor.inlayModel.getElementAt(Point(0, box[0]))).isNull()
    assertThat(editor.xyToVisualPosition(Point(0, box[0])).line).isEqualTo(1)
  }

  @Test
  fun `block inlays sit outside the line box`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val model = editor.inlayModel
    val above = model.addBlockElement(RESIZED_LINE_START, InlayProperties().showAbove(true), FixedHeightRenderer(5))!!
    val below = model.addBlockElement(RESIZED_LINE_END, InlayProperties().relatesToPrecedingText(true), FixedHeightRenderer(7))!!
    val box = editor.visualLineToYRange(1)
    assertThat(above.bounds!!.y + above.heightInPixels).isEqualTo(box[0])
    assertThat(below.bounds!!.y).isEqualTo(box[1])
    assertThat(editor.visualLineToY(1)).isEqualTo(box[0] + expectedHeadroom(editor))
    assertThat(editor.visualLineToY(2)).isEqualTo(box[1] + 7)
  }

  @Test
  fun `the editor paints block inlays where their bounds are`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val model = editor.inlayModel
    val aboveRenderer = PaintRecordingRenderer(5)
    val belowRenderer = PaintRecordingRenderer(7)
    val above = model.addBlockElement(RESIZED_LINE_START, InlayProperties().showAbove(true), aboveRenderer)!!
    val below = model.addBlockElement(RESIZED_LINE_END, InlayProperties().relatesToPrecedingText(true), belowRenderer)!!
    paint(editor)
    assertThat(aboveRenderer.paintedY).isEqualTo(above.bounds!!.y)
    assertThat(belowRenderer.paintedY).isEqualTo(below.bounds!!.y)
  }

  @Test
  fun `the gutter paints the icons of block inlays at the same place in the inlays of a tall line`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val model = editor.inlayModel
    val aboveTall = IconInlayRenderer()
    val belowTall = IconInlayRenderer()
    val abovePlain = IconInlayRenderer()
    val aboveTallInlay = model.addBlockElement(RESIZED_LINE_START, InlayProperties().showAbove(true), aboveTall)!!
    val belowTallInlay = model.addBlockElement(RESIZED_LINE_END, InlayProperties().relatesToPrecedingText(true), belowTall)!!
    val plainLineStart = editor.document.getLineStartOffset(2)
    val abovePlainInlay = model.addBlockElement(plainLineStart, InlayProperties().showAbove(true), abovePlain)!!
    editor.gutterComponentEx.revalidateMarkup()
    paintGutter(editor)
    val plainShift = abovePlain.icon.paintedY!! - abovePlainInlay.bounds!!.y
    assertThat(aboveTall.icon.paintedY!! - aboveTallInlay.bounds!!.y).isEqualTo(plainShift)
    assertThat(belowTall.icon.paintedY!! - belowTallInlay.bounds!!.y).isEqualTo(plainShift)
  }

  @Test
  fun `the caret on a tall line spans the line box`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    editor.caretModel.moveToOffset(RESIZED_LINE_START)
    val tall = caretLocation(editor)
    assertThat(tall.headroom).isEqualTo(expectedHeadroom(editor))
    assertThat(tall.footroom).isEqualTo(expectedFootroom(editor))
    editor.caretModel.moveToOffset(0)
    val plain = caretLocation(editor)
    assertThat(plain.headroom).isZero()
    assertThat(plain.footroom).isZero()
  }

  @Test
  fun `the caret row fills the line box`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    editor.settings.isCaretRowShown = true
    editor.colorsScheme.setColor(EditorColors.CARET_ROW_COLOR, CARET_ROW_COLOR)
    editor.caretModel.moveToOffset(RESIZED_LINE_START)
    val image = paint(editor)
    val box = editor.visualLineToYRange(1)
    val x = IMAGE_WIDTH - 5
    assertThat(Color(image.getRGB(x, box[0]))).isEqualTo(CARET_ROW_COLOR)
    assertThat(Color(image.getRGB(x, box[1] - 1))).isEqualTo(CARET_ROW_COLOR)
    assertThat(Color(image.getRGB(x, box[0] - 1))).isNotEqualTo(CARET_ROW_COLOR)
    assertThat(Color(image.getRGB(x, box[1]))).isNotEqualTo(CARET_ROW_COLOR)
  }

  @Test
  fun `the background after the line end fills the line box`(): Unit = withEditor(text = BOX_TEXT) { editor ->
    resize(editor, BOX_LINE_START, BOX_LINE_END)
    val highlighter = editor.markupModel.addRangeHighlighter(
      BOX_LINE_START,
      BOX_LINE_END,
      HighlighterLayer.ADDITIONAL_SYNTAX,
      boxAttributes(),
      HighlighterTargetArea.EXACT_RANGE,
    ) as RangeHighlighterEx
    highlighter.isAfterEndOfLine = true
    val x = editor.offsetToXY(BOX_LINE_END).x + EditorUtil.getPlainSpaceWidth(editor) / 2
    assertRoomHasBoxColor(editor, paint(editor), x)
  }

  @Test
  fun `the background of the prefix text fills the line box`(): Unit = withEditor(text = BOX_TEXT) { editor ->
    resize(editor, 0, 1)
    editor.settings.isCaretRowShown = false
    editor.setPrefixTextAndAttributes("> ", boxAttributes())
    assertRoomHasBoxColor(editor, paint(editor), x = 2, visualLine = 0)
  }

  @Test
  fun `the background of a line extension fills the line box`(): Unit = withEditor(text = BOX_TEXT) { editor ->
    resize(editor, BOX_LINE_START, BOX_LINE_END)
    editor.registerLineExtensionPainter { line ->
      if (line == 1) listOf(LineExtensionInfo("      ", boxAttributes())) else emptyList()
    }
    paint(editor) // the first paint updates the size for the line extensions
    val x = editor.offsetToXY(BOX_LINE_END).x + 3 * EditorUtil.getPlainSpaceWidth(editor)
    assertRoomHasBoxColor(editor, paint(editor), x)
  }

  @Test
  fun `the background of a fold placeholder fills the line box`(): Unit = withEditor(text = BOX_TEXT) { editor ->
    resize(editor, BOX_LINE_START, BOX_LINE_END)
    val inner = editor.markupModel.addRangeHighlighter(
      BOX_FOLD_START + 1,
      BOX_LINE_END - 1,
      HighlighterLayer.ADDITIONAL_SYNTAX,
      boxAttributes(),
      HighlighterTargetArea.EXACT_RANGE,
    ) as RangeHighlighterEx
    inner.isVisibleIfFolded = true
    editor.colorsScheme.setColor(EditorColors.FOLDED_TEXT_BORDER_COLOR, null)
    collapse(editor, BOX_FOLD_START, BOX_LINE_END)
    val x = (editor.offsetToXY(BOX_FOLD_START).x + editor.offsetToXY(BOX_LINE_END).x) / 2
    assertRoomHasBoxColor(editor, paint(editor), x)
    editor.colorsScheme.setColor(EditorColors.FOLDED_TEXT_BORDER_COLOR, BORDER_COLOR)
    val image = paint(editor)
    val box = editor.visualLineToYRange(1)
    assertThat(Color(image.getRGB(x, box[0]))).describedAs("border at the top").isEqualTo(BORDER_COLOR)
    assertThat(Color(image.getRGB(x, box[1] - 1))).describedAs("border at the bottom").isEqualTo(BORDER_COLOR)
  }

  @Test
  fun `a line marker of a tall line spans the line box`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val highlighter = editor.markupModel.addLineHighlighter(1, HighlighterLayer.ADDITIONAL_SYNTAX, null)
    var painted: Rectangle? = null
    highlighter.lineMarkerRenderer = LineMarkerRenderer { _, _, r -> painted = Rectangle(r) }
    paintGutter(editor)
    val rectangle = painted!!
    val box = editor.visualLineToYRange(1)
    assertThat(rectangle.y).isEqualTo(box[0])
    assertThat(rectangle.y + rectangle.height).isEqualTo(box[1])
  }

  @Test
  fun `the y range of a tall logical line is its line box`(): Unit = withEditor { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END)
    val box = editor.visualLineToYRange(1)
    val range = EditorUtil.logicalLineToYRange(editor, 1).first
    assertThat(range.intervalStart()).isEqualTo(box[0])
    assertThat(range.intervalEnd()).isEqualTo(box[1])
    assertThat(EditorUtil.yToLogicalLineNoCustomRenderers(editor, box[0])).isEqualTo(1)
    assertThat(EditorUtil.yToLogicalLineNoCustomRenderers(editor, box[1] - 1)).isEqualTo(1)
  }

  @Test
  fun `scroll to caret shows the whole line box of a tall line`(): Unit = withEditor(text = SCROLL_TEXT) { editor ->
    assertScrollShowsLineBox(editor) { line ->
      editor.caretModel.moveToOffset(editor.document.getLineStartOffset(line))
      editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
    }
  }

  @Test
  fun `scroll to a logical position shows the whole line box of a tall line`(): Unit = withEditor(text = SCROLL_TEXT) { editor ->
    assertScrollShowsLineBox(editor) { line ->
      editor.scrollingModel.scrollTo(LogicalPosition(line, 0), ScrollType.MAKE_VISIBLE)
    }
  }

  @Test
  fun `page down puts the top of a line box at the top of the view`(): Unit = withEditor(text = "line\n".repeat(60)) { editor ->
    val document = editor.document
    resize(editor, document.getLineStartOffset(2), document.getLineEndOffset(20))
    EditorTestUtil.setEditorVisibleSize(editor, 80, 5)
    editor.scrollingModel.disableAnimation()
    editor.scrollingModel.scrollVertically(0)
    EditorActionUtil.moveCaretPageDown(editor, false)
    val top = editor.scrollingModel.verticalScrollOffset
    val topLine = editor.yToVisualLine(top)
    assertThat(editor.view.lineRooms.room(topLine).headroom).isPositive()
    assertThat(top).isEqualTo(editor.visualLineToYRange(topLine)[0])
  }

  @Test
  fun `page down inside a line taller than the view scrolls by one page`(): Unit = withEditor(
    text = "a\nb\n" + "line\n".repeat(60),
  ) { editor ->
    resize(editor, RESIZED_LINE_START, RESIZED_LINE_END, em = FontSizeEm.MAX_VALUE)
    EditorTestUtil.setEditorVisibleSize(editor, 80, 2)
    editor.settings.verticalScrollOffset = 0
    editor.scrollingModel.disableAnimation()
    val lineHeight = editor.lineHeight
    val box = editor.visualLineToYRange(1)
    val start = editor.visualLineToY(1) - 2 * lineHeight - 1
    assertThat(start).isGreaterThan(box[0])
    assertThat(start + 2 * lineHeight).isLessThan(box[1])
    editor.scrollingModel.scrollVertically(start)
    EditorActionUtil.moveCaretPageDown(editor, false)
    assertThat(editor.scrollingModel.verticalScrollOffset).isEqualTo(start + 2 * lineHeight)
    assertThat(editor.caretModel.visualPosition.line).isEqualTo(1)
  }

  @Test
  @Suppress("SuspiciousPackagePrivateAccess")
  fun `a scroll keeps a line box visible with the smallest move`() {
    assertThat(ScrollingModelImpl.keepVisible(100, 50, 90, 110)).isEqualTo(90)
    assertThat(ScrollingModelImpl.keepVisible(100, 50, 140, 160)).isEqualTo(110)
    assertThat(ScrollingModelImpl.keepVisible(100, 50, 110, 140)).isEqualTo(100)
    assertThat(ScrollingModelImpl.keepVisible(100, 50, 80, 200)).isEqualTo(100)
  }

  @Test
  fun `random changes keep the line metrics equal to a fresh build and the line boxes consistent`(): Unit = withEditor(
    text = WRAPPED_TEXT,
  ) { editor ->
    EditorTestUtil.configureSoftWraps(editor, 25)
    val random = Random(42)
    val highlighters = ArrayList<RangeHighlighter>()
    var updates = 0
    var foldUpdates = 0
    var inlayUpdates = 0
    repeat(400) { step ->
      val builds = editor.lineMetrics.getBuildCount()
      val stamp = editor.document.modificationStamp
      val folds = foldState(editor)
      val inlays = inlineInlays(editor).size
      applyRandomChange(editor, random, highlighters)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      val noBuild = editor.lineMetrics.getBuildCount() == builds
      if (editor.document.modificationStamp != stamp && noBuild) {
        updates++
      }
      if (editor.document.modificationStamp == stamp && foldState(editor) != folds && noBuild) {
        foldUpdates++
      }
      if (editor.document.modificationStamp == stamp && inlineInlays(editor).size != inlays && noBuild) {
        inlayUpdates++
      }
      checkConsistent(editor, step)
    }
    assertThat(updates).describedAs("document changes that updated the metrics without a full build").isGreaterThan(50)
    assertThat(foldUpdates).describedAs("fold changes that updated the metrics without a full build").isGreaterThan(20)
    assertThat(inlayUpdates).describedAs("inlay changes that updated the metrics without a full build").isGreaterThan(20)
  }

  /**
   * Adds or removes a resizing highlighter, inserts or deletes text, adds, toggles or removes a fold region,
   * adds or removes an inline inlay, or changes the soft wrap width, at random.
   * A new fold region starts and ends at a random offset of its lines, so it can join two tall lines on one visual line.
   * A new inline inlay has a random width, so it can change the soft wraps of its line. Some inlay changes run in an inlay batch.
   * A new soft wrap width recalculates all soft wraps.
   */
  private fun applyRandomChange(editor: EditorImpl, random: Random, highlighters: MutableList<RangeHighlighter>) {
    val document = editor.document
    val operation = random.nextInt(9)
    val line = random.nextInt(document.lineCount)
    val lineStart = document.getLineStartOffset(line)
    val lineEnd = document.getLineEndOffset(line)
    if (operation == 0 && lineEnd > lineStart) {
      val end = document.getLineEndOffset(minOf(document.lineCount - 1, line + random.nextInt(2)))
      highlighters += resize(editor, lineStart, end, 1.2f + random.nextFloat())
      return
    }
    if (operation == 1 && highlighters.isNotEmpty()) {
      highlighters.removeAt(random.nextInt(highlighters.size)).dispose()
      return
    }
    if (operation == 2) {
      val offset = random.nextInt(document.textLength + 1)
      WriteCommandAction.runWriteCommandAction(null) {
        document.insertString(offset, if (random.nextBoolean()) "x\nnew line " else "inserted ")
      }
      return
    }
    if (operation == 3 && document.textLength > 50) {
      val start = random.nextInt(document.textLength - 40)
      WriteCommandAction.runWriteCommandAction(null) {
        document.deleteString(start, start + 1 + random.nextInt(40))
      }
      return
    }
    if (operation == 4) {
      val endLine = minOf(document.lineCount - 1, line + 1 + random.nextInt(3))
      val endLineStart = document.getLineStartOffset(endLine)
      val endLineEnd = document.getLineEndOffset(endLine)
      val foldStart = lineStart + random.nextInt(lineEnd - lineStart + 1)
      val foldEnd = endLineStart + random.nextInt(endLineEnd - endLineStart + 1)
      if (foldEnd <= foldStart) {
        return
      }
      editor.foldingModel.runBatchFoldingOperation {
        val region = editor.foldingModel.addFoldRegion(foldStart, foldEnd, "...")
        if (region != null) {
          region.isExpanded = random.nextBoolean()
        }
      }
      return
    }
    if (operation == 7) {
      editor.inlayModel.execute(random.nextInt(4) == 0) {
        changeInlineInlay(editor, random)
      }
      return
    }
    if (operation == 8) {
      val applianceManager = editor.softWrapModel.applianceManager
      val width = (10 + random.nextInt(30)) * SOFT_WRAP_CHAR_WIDTH + 1
      (applianceManager.widthProvider as EditorTestUtil.TestWidthProvider).visibleAreaWidth = width
      applianceManager.updateAvailableArea()
      editor.softWrapModel.prepareToMapping() // a paint maps the offsets first, so the soft wraps follow the new width
      return
    }
    val regions = editor.foldingModel.allFoldRegions
    if (operation == 5 && regions.isNotEmpty()) {
      val region = regions[random.nextInt(regions.size)]
      editor.foldingModel.runBatchFoldingOperation {
        region.isExpanded = !region.isExpanded
      }
      return
    }
    if (operation == 6 && regions.isNotEmpty()) {
      val region = regions[random.nextInt(regions.size)]
      editor.foldingModel.runBatchFoldingOperation {
        editor.foldingModel.removeFoldRegion(region)
      }
    }
  }

  /**
   * Removes an inline inlay or adds one with a random width, at random.
   */
  private fun changeInlineInlay(editor: EditorImpl, random: Random) {
    val inlays = inlineInlays(editor)
    if (inlays.isNotEmpty() && random.nextBoolean()) {
      Disposer.dispose(inlays[random.nextInt(inlays.size)])
    } else {
      val width = (1 + random.nextInt(15)) * SOFT_WRAP_CHAR_WIDTH
      editor.inlayModel.addInlineElement(random.nextInt(editor.document.textLength + 1), WideRenderer(width))
    }
  }

  /**
   * Checks that the published rooms equal a build from all highlighters and that the line boxes follow each other without gaps.
   */
  private fun checkConsistent(editor: EditorImpl, step: Int) {
    val lineCount = editor.visibleLineCount
    val built = (0..lineCount).map { editor.view.lineRooms.room(it) }
    val changed = editor.lineMetrics.rebuild()
    val fresh = (0..lineCount).map { editor.view.lineRooms.room(it) }
    assertThat(built).describedAs("step $step").isEqualTo(fresh)
    assertThat(changed).describedAs("step $step").isFalse()
    var previousBottom = editor.visualLineToYRange(0)[0]
    for (visualLine in 0 until lineCount) {
      val box = editor.visualLineToYRange(visualLine)
      val rowTop = editor.visualLineToY(visualLine)
      assertThat(box[0]).describedAs("step $step, line $visualLine").isEqualTo(previousBottom)
      assertThat(rowTop).describedAs("step $step, line $visualLine").isBetween(box[0], box[1] - 1)
      assertThat(editor.yToVisualLine(box[0])).describedAs("step $step, line $visualLine").isEqualTo(visualLine)
      assertThat(editor.yToVisualLine(box[1] - 1)).describedAs("step $step, line $visualLine").isEqualTo(visualLine)
      previousBottom = box[1]
    }
  }

  /**
   * Makes the line [SCROLL_LINE] of [SCROLL_TEXT] tall.
   * Scrolls the view, so that the text row of the line is visible and the view cuts its headroom.
   * A scroll to the text row then keeps the view, so only the line box makes the scroll move.
   * Then [scroll] scrolls to the line, and the whole line box must be visible.
   */
  private fun assertScrollShowsLineBox(editor: EditorImpl, scroll: (Int) -> Unit) {
    val lineStart = editor.document.getLineStartOffset(SCROLL_LINE)
    resize(editor, lineStart, lineStart + "line".length)
    EditorTestUtil.setEditorVisibleSize(editor, 80, 10)
    editor.settings.verticalScrollOffset = 0
    editor.scrollingModel.disableAnimation()
    val rowTop = editor.visualLineToY(SCROLL_LINE)
    assertThat(editor.visualLineToYRange(SCROLL_LINE)[0]).isLessThan(rowTop - 1)
    editor.scrollingModel.scrollVertically(rowTop - 1)
    scroll(SCROLL_LINE)
    val box = editor.visualLineToYRange(SCROLL_LINE)
    val visibleArea = editor.scrollingModel.visibleArea
    assertThat(visibleArea.y).isLessThanOrEqualTo(box[0])
    assertThat(visibleArea.y + visibleArea.height).isGreaterThanOrEqualTo(box[1])
  }

  private fun resizedLineWidth(editor: EditorImpl, shift: Int = 0): Int {
    return editor.offsetToXY(RESIZED_LINE_END + shift).x - editor.offsetToXY(RESIZED_LINE_START + shift).x
  }

  private fun stickyLineWidth(editor: EditorImpl, shift: Int = 0): Int {
    editor.isStickyLinePainting = true
    try {
      return resizedLineWidth(editor, shift)
    } finally {
      editor.isStickyLinePainting = false
    }
  }

  /**
   * Adds a resizing highlighter, and lets the editor apply the change, which it defers to its next event.
   */
  private fun resize(
    editor: EditorImpl,
    start: Int,
    end: Int,
    em: Float = EM,
    targetArea: HighlighterTargetArea = HighlighterTargetArea.EXACT_RANGE,
  ): RangeHighlighter {
    val highlighter = editor.markupModel.addRangeHighlighter(
      start,
      end,
      HighlighterLayer.ADDITIONAL_SYNTAX,
      resizingAttributes(em),
      targetArea,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    return highlighter
  }

  private fun resizingAttributes(em: Float = EM): TextAttributes {
    val attributes = TextAttributes()
    attributes.fontSizeEm = FontSizeEm.of(em)
    return attributes
  }

  private fun inlineInlays(editor: EditorImpl): List<Inlay<*>> {
    return editor.inlayModel.getInlineElementsInRange(0, editor.document.textLength)
  }

  private fun boxAttributes(): TextAttributes {
    val attributes = TextAttributes()
    attributes.backgroundColor = BOX_COLOR
    return attributes
  }

  /**
   * Checks that the column [x] of [image] has [BOX_COLOR] in the middle of the headroom and the footroom of [visualLine].
   */
  private fun assertRoomHasBoxColor(editor: EditorImpl, image: BufferedImage, x: Int, visualLine: Int = 1) {
    val box = editor.visualLineToYRange(visualLine)
    val rowTop = editor.visualLineToY(visualLine)
    assertThat(rowTop).isGreaterThan(box[0] + 1)
    assertThat(Color(image.getRGB(x, (box[0] + rowTop) / 2))).describedAs("headroom").isEqualTo(BOX_COLOR)
    assertThat(Color(image.getRGB(x, (rowTop + editor.lineHeight + box[1]) / 2))).describedAs("footroom").isEqualTo(BOX_COLOR)
  }

  /**
   * Gives the range and the state of each fold region of [editor].
   */
  private fun foldState(editor: EditorImpl): List<List<Any>> {
    return editor.foldingModel.allFoldRegions.map { listOf(it.startOffset, it.endOffset, it.isExpanded) }
  }

  /**
   * Collapses a new fold region from [start] to [end].
   */
  private fun collapse(editor: EditorImpl, start: Int, end: Int) {
    editor.foldingModel.runBatchFoldingOperation {
      editor.foldingModel.addFoldRegion(start, end, "...")!!.isExpanded = false
    }
  }

  /**
   * Checks that the visual line of both lines of [JOINED_TEXT] gets the headroom and the footroom of [em].
   * Also checks that the line boxes have no gaps.
   */
  private fun assertJoinedLineBox(editor: EditorImpl, em: Float) {
    val box = editor.visualLineToYRange(1)
    assertThat(box[0]).isEqualTo(editor.visualLineToYRange(0)[1])
    assertThat(box[1] - box[0]).isEqualTo(editor.lineHeight + expectedHeadroom(editor, em) + expectedFootroom(editor, em))
    assertThat(editor.visualLineToYRange(2)[0]).isEqualTo(box[1])
  }

  private fun expectedHeadroom(editor: EditorImpl, em: Float = EM): Int {
    return maxOf(0, (editor.view.glyphAscent * em).roundToInt() - editor.ascent)
  }

  private fun expectedFootroom(editor: EditorImpl, em: Float = EM): Int {
    val resizedAscent = (editor.view.glyphAscent * em).roundToInt()
    val resizedDescent = ((editor.view.glyphAscent + editor.view.glyphDescent) * em).roundToInt() - resizedAscent
    return maxOf(0, resizedDescent - (editor.lineHeight - editor.ascent))
  }

  /**
   * Gives the caret location after a paint. The editor measures the carets in its paint.
   */
  private fun caretLocation(editor: EditorImpl): CaretRectangle {
    paint(editor)
    return editor.getCaretCursor(false)!!.locations().single()
  }

  private fun paint(editor: EditorImpl): BufferedImage {
    val component = editor.contentComponent
    val height = editor.visualLineToYRange(editor.visibleLineCount)[1]
    component.setSize(IMAGE_WIDTH, height)
    val image = BufferedImage(IMAGE_WIDTH, height, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
      graphics.clipRect(0, 0, IMAGE_WIDTH, height)
      component.paint(graphics)
    } finally {
      graphics.dispose()
    }
    return image
  }

  /**
   * Paints the gutter of [editor], so that its line marker renderers get their rectangles.
   */
  private fun paintGutter(editor: EditorImpl) {
    val gutter = editor.gutterComponentEx
    val height = editor.visualLineToYRange(editor.visibleLineCount)[1]
    val width = maxOf(1, gutter.preferredSize.width)
    gutter.setSize(width, height)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
      graphics.clipRect(0, 0, width, height)
      gutter.paint(graphics)
    } finally {
      graphics.dispose()
    }
  }

  /**
   * Runs [test] on the EDT with an editor of [text].
   */
  private fun withEditor(text: String = TEXT, test: (EditorImpl) -> Unit) {
    runInEdtAndWait {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument("")) as EditorImpl
      try {
        ApplicationManager.getApplication().runWriteAction {
          editor.document.setText(text)
        }
        test(editor)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }

  private class FixedHeightRenderer(private val height: Int) : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int = 10

    override fun calcHeightInPixels(inlay: Inlay<*>): Int = height
  }

  private class WideRenderer(private val width: Int) : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int = width
  }

  private class PaintRecordingRenderer(private val height: Int) : EditorCustomElementRenderer {
    var paintedY: Int? = null // the top of the last paint

    override fun calcWidthInPixels(inlay: Inlay<*>): Int = 10

    override fun calcHeightInPixels(inlay: Inlay<*>): Int = height

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
      paintedY = targetRegion.y.roundToInt()
    }
  }

  private class IconInlayRenderer : EditorCustomElementRenderer {
    val icon = PaintRecordingIcon()

    override fun calcWidthInPixels(inlay: Inlay<*>): Int = 10

    override fun calcHeightInPixels(inlay: Inlay<*>): Int = 20

    override fun calcGutterIconRenderer(inlay: Inlay<*>): GutterIconRenderer {
      return object : GutterIconRenderer(), DumbAware {
        override fun getIcon(): Icon = this@IconInlayRenderer.icon

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
      }
    }
  }

  private class PaintRecordingIcon : Icon {
    var paintedY: Int? = null // the top of the last paint

    override fun paintIcon(c: Component?, g: Graphics?, x: Int, y: Int) {
      paintedY = y
    }

    override fun getIconWidth(): Int = 8

    override fun getIconHeight(): Int = 8
  }
}
