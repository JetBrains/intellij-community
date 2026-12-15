// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.ui.paint.PaintUtil
import com.intellij.ui.scale.JBUIScale
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Area
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D

/**
 * A visual line of a hunk frame: its hunk line kind and its y range.
 * The [kind] is null for a line without a row background, such as a context line of a fence.
 */
internal class FrameRow(val kind: HunkLineKind?, val top: Int, var bottom: Int)

/**
 * Paints the lines of a hunk as one rounded frame. The hunk header line stays above the frame.
 * The frame starts at the left side of the text and ends at [rightEdge]. The outline takes the color of [PatchHighlighterColors.HUNK_FRAME].
 * The editor of a patch file fills the frame with the context line background, and a fence fills it with the editor background.
 */
internal object HunkFrame {
  /** The space between a frame and the vertical scrollbar, in unscaled pixels. The value of a Markdown fence. */
  private const val RIGHT_GAP = 12

  /** Returns the right side of a frame: a gap before the vertical scrollbar, as a Markdown fence ends. */
  fun rightEdge(editor: Editor): Int {
    val visibleArea = editor.scrollingModel.visibleArea
    val scrollPane = (editor as? EditorEx)?.scrollPane
    val scrollbarWidth = if (scrollPane != null && (editor as EditorEx).verticalScrollbarOrientation != EditorEx.VERTICAL_SCROLLBAR_LEFT) {
      scrollPane.verticalScrollBar.width
    }
    else 0
    return visibleArea.x + visibleArea.width - scrollbarWidth - JBUIScale.scale(RIGHT_GAP)
  }

  /** Returns the offset of the start of the visual [line]. */
  fun visualLineStart(editor: Editor, line: Int): Int =
    if (editor is EditorImpl) editor.visualLineStartOffset(line) else editor.visualPositionToOffset(VisualPosition(line, 0))

  /**
   * Fills the frame of [rows] from [left] to [right] with [fill].
   * Each row with a kind other than a context line fills its row with the background of its kind, inside the frame.
   */
  fun paintFill(editor: Editor, graphics: Graphics2D, rows: List<FrameRow>, left: Int, right: Int, fill: Color?) {
    val shape = shape(editor, rows, left, right) ?: return
    if (fill != null) fill(graphics, fill, shape)
    val scheme = editor.colorsScheme
    for ((index, row) in rows.withIndex()) {
      val kind = row.kind ?: continue
      val key = PatchHighlighterColors.keyOf(kind).takeIf { it != PatchHighlighterColors.CONTEXT_LINE } ?: continue
      val color = scheme.getAttributes(key)?.backgroundColor ?: continue
      val rect = Rectangle2D.Double(left.toDouble(), row.top.toDouble(), (right - left).toDouble(), (row.bottom - row.top).toDouble())
      fill(graphics, color, if (index == 0 || index == rows.lastIndex) Area(shape).apply { intersect(Area(rect)) } else rect)
    }
  }

  /** Draws the outline of the frame of [rows] inside its bounds. */
  fun paintOutline(editor: Editor, graphics: Graphics2D, rows: List<FrameRow>, left: Int, right: Int) {
    val color = editor.colorsScheme.getColor(PatchHighlighterColors.HUNK_FRAME) ?: return
    val shape = shape(editor, rows, left, right, inset = 0.5) ?: return
    val oldStroke = graphics.stroke
    graphics.color = color
    graphics.stroke = BasicStroke(1f)
    PaintUtil.paintWithAA(graphics, RenderingHints.VALUE_ANTIALIAS_ON) { graphics.draw(shape) }
    graphics.stroke = oldStroke
  }

  /**
   * Returns the rounded shape of [rows], or null when it has no area.
   * A row ends at the top of the next row, so a block inlay between two lines belongs to the line above it.
   */
  private fun shape(editor: Editor, rows: List<FrameRow>, left: Int, right: Int, inset: Double = 0.0): Shape? {
    if (rows.isEmpty() || left >= right) return null
    for (index in 0 until rows.lastIndex) rows[index].bottom = rows[index + 1].top
    val top = rows.first().top + inset
    val bottom = rows.last().bottom - inset
    val width = right - left - 2 * inset
    if (width <= 0 || bottom <= top) return null
    val radius = minOf(editor.lineHeight / 6.0, width / 2, (bottom - top) / 2)
    return RoundRectangle2D.Double(left + inset, top, width, bottom - top, radius * 2, radius * 2)
  }

  private fun fill(graphics: Graphics2D, color: Color, shape: Shape) {
    graphics.color = color
    PaintUtil.paintWithAA(graphics, RenderingHints.VALUE_ANTIALIAS_ON) { graphics.fill(shape) }
  }
}
