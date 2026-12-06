// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.Graphics2DDelegate
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.font.GlyphVector
import java.awt.image.BufferedImage
import javax.swing.Icon

@TestApplication
class GutterLineNumbersPaintTest {
  @Test
  fun `a line number icon after a fold replaces the number of its own line`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assumeTrue(ExperimentalUI.isNewUI(), "Only the new UI shows an icon over a line number")
    val settings = UISettings.getInstance()
    val oldShowBreakpoints = settings.showBreakpointsOverLineNumbers
    settings.showBreakpointsOverLineNumbers = true
    try {
      val factory = EditorFactory.getInstance()
      val document = factory.createDocument(TEXT)
      val editor = factory.createEditor(document) as EditorImpl
      try {
        editor.settings.isLineNumbersShown = true
        editor.foldingModel.runBatchFoldingOperation {
          val fold = editor.foldingModel.addFoldRegion(document.getLineStartOffset(1), document.getLineEndOffset(2), "...")!!
          fold.isExpanded = false
        }
        val iconLine = 4
        val highlighter = editor.markupModel.addRangeHighlighter(
          document.getLineStartOffset(iconLine),
          document.getLineEndOffset(iconLine),
          HighlighterLayer.ERROR,
          null,
          HighlighterTargetArea.LINES_IN_RANGE
        )
        highlighter.gutterIconRenderer = LineNumbersIconRenderer()
        UIUtil.dispatchAllInvocationEvents()
        val textY = paintLineNumbers(editor, Rectangle(0, 0, WIDTH, HEIGHT))
        // visual lines: 0, the fold of lines 1-2, 3, 4 with the icon, 5
        val iconVisualLine = editor.offsetToVisualLine(document.getLineStartOffset(iconLine))
        val expectedY = (0..4).filter { it != iconVisualLine }.map { editor.visualLineToY(it) + editor.ascent }
        assertEquals(3, iconVisualLine)
        assertEquals(expectedY, textY)
      }
      finally {
        factory.releaseEditor(editor)
      }
    }
    finally {
      settings.showBreakpointsOverLineNumbers = oldShowBreakpoints
    }
  }

  @Test
  fun `focus mode paints the line numbers of the clip only`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    withEditor(MANY_LINES) { editor ->
      focusFromDocumentStart(editor, editor.document.textLength)
      val textY = paintLineNumbers(editor, clipOfFocusTestLines(editor))
      assertEquals(FOCUS_TEST_CLIP_LINES.map { editor.visualLineToY(it) + editor.ascent }, textY)
    }
  }

  @Test
  fun `focus mode above the clip paints no line number`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    withEditor(MANY_LINES) { editor ->
      focusFromDocumentStart(editor, editor.document.getLineEndOffset(2))
      val textY = paintLineNumbers(editor, clipOfFocusTestLines(editor))
      assertEquals(emptyList<Int>(), textY)
    }
  }

  private fun withEditor(text: String, action: (EditorImpl) -> Unit) {
    val factory = EditorFactory.getInstance()
    val editor = factory.createEditor(factory.createDocument(text)) as EditorImpl
    try {
      editor.settings.isLineNumbersShown = true
      action(editor)
    }
    finally {
      factory.releaseEditor(editor)
    }
  }

  private fun focusFromDocumentStart(editor: EditorImpl, endOffset: Int) {
    val model = editor.focusModeModel
    model.createFocusRegion(0, endOffset)
    val caret = editor.caretModel.primaryCaret
    caret.moveToOffset(0)
    model.applyFocusMode(caret)
    assertNotNull(editor.focusModeRange)
  }

  private fun clipOfFocusTestLines(editor: EditorImpl): Rectangle {
    val top = editor.visualLineToY(FOCUS_TEST_CLIP_LINES.first)
    return Rectangle(0, top, WIDTH, editor.visualLineToY(FOCUS_TEST_CLIP_LINES.last + 1) - top)
  }

  /**
   * Paints the gutter of [editor] in [clip] and returns the baselines of the drawn line numbers.
   */
  private fun paintLineNumbers(editor: EditorImpl, clip: Rectangle): List<Int> {
    val gutter = editor.gutterComponentEx as EditorGutterComponentImpl
    gutter.setBounds(0, 0, WIDTH, IMAGE_HEIGHT)
    val image = BufferedImage(WIDTH, IMAGE_HEIGHT, BufferedImage.TYPE_INT_ARGB)
    val graphics = TextRecordingGraphics(image.createGraphics())
    graphics.clip(clip)
    try {
      gutter.paintComponent(graphics)
    }
    finally {
      graphics.dispose()
    }
    return graphics.textY
  }

  private class LineNumbersIconRenderer : GutterIconRenderer() {
    override fun getIcon(): Icon {
      return AllIcons.Debugger.Db_set_breakpoint
    }

    override fun getAlignment(): Alignment {
      return Alignment.LINE_NUMBERS
    }

    override fun equals(other: Any?): Boolean {
      return other is LineNumbersIconRenderer
    }

    override fun hashCode(): Int {
      return 0
    }
  }

  private class TextRecordingGraphics(delegate: Graphics2D) : Graphics2DDelegate(delegate) {
    val textY = ArrayList<Int>()

    override fun drawString(str: String, x: Int, y: Int) {
      textY.add(y)
      super.drawString(str, x, y)
    }

    override fun drawString(str: String, x: Float, y: Float) {
      textY.add(y.toInt())
      super.drawString(str, x, y)
    }

    override fun drawGlyphVector(g: GlyphVector, x: Float, y: Float) {
      textY.add(y.toInt())
      super.drawGlyphVector(g, x, y)
    }
  }

  private companion object {
    const val WIDTH = 100
    const val HEIGHT = 200
    const val IMAGE_HEIGHT = 1000
    const val TEXT = "a\nb\nc\nd\ne\nf"
    val MANY_LINES = (0 until 30).joinToString("\n") { "line$it" }
    val FOCUS_TEST_CLIP_LINES = 10..12
  }
}
