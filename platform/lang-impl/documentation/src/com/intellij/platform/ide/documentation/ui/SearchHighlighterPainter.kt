// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DuplicatedCode") // extracted from org.jetbrains.r.rendering.toolwindow.RDocumentationComponent

package com.intellij.platform.ide.documentation.ui

import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.GlobalEditorScheme
import com.intellij.ui.ColorUtil
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.Shape
import javax.swing.text.Highlighter
import javax.swing.text.JTextComponent
import javax.swing.text.Position

internal class SearchHighlighterPainter(private val selectedOffset: Int) : Highlighter.HighlightPainter {

  override fun paint(g: Graphics, p0: Int, p1: Int, bounds: Shape, c: JTextComponent) {
    val current = p0 == selectedOffset
    val mapper = c.ui

    val rec0: Rectangle = mapper.modelToView2D(c, p0, Position.Bias.Forward)?.bounds ?: return
    val rec1: Rectangle = mapper.modelToView2D(c, p1, Position.Bias.Forward)?.bounds ?: return

    val borderColor = getBorderColor(current)
    val backgroundColor = getBackgroundColor(current)
    val g2d = g.create() as Graphics2D
    try {
      // one line selection
      if (rec0.y == rec1.y) {
        val target = rec0.union(rec1)
        drawRectangle(g2d, target, backgroundColor, borderColor)
      }
      else {
        drawMultiLineSelection(bounds, rec0, rec1, g2d, backgroundColor, borderColor)
      }
    }
    finally {
      g2d.dispose()
    }
  }
}

private fun drawRectangle(
  g2d: Graphics2D,
  target: Rectangle,
  backgroundColor: Color?,
  borderColor: Color?,
) {
  if (backgroundColor != null) {
    g2d.color = backgroundColor
    g2d.fillRect(target.x, target.y, target.width, target.height - 1)
  }
  if (borderColor != null) {
    g2d.color = borderColor
    g2d.drawRect(target.x, target.y, target.width, target.height - 1)
  }
}

private fun drawMultiLineSelection(
  bounds: Shape,
  rec0: Rectangle,
  rec1: Rectangle,
  g2d: Graphics2D,
  backgroundColor: Color?,
  borderColor: Color?,
) {
  val area = bounds.bounds
  val rec0ToMarginWidth = area.x + area.width - rec0.x
  val secondLineY = rec0.y + rec0.height
  val firstLineRectangle = Rectangle(rec0.x, rec0.y, rec0ToMarginWidth, rec0.height)
  val lastLineRectangle = Rectangle(area.x, rec1.y, (rec1.x - area.x), rec1.height)
  // draw first line
  drawRectangle(g2d, firstLineRectangle, backgroundColor, borderColor)
  // draw middle lines
  val multiline = secondLineY != rec1.y
  if (multiline) {
    drawRectangle(g2d, Rectangle(area.x, secondLineY, area.width, rec1.y - secondLineY), backgroundColor, borderColor)
    // clear border between the first and the middle
    if (backgroundColor != null) {
      g2d.color = backgroundColor
      g2d.fillRect(firstLineRectangle.x, firstLineRectangle.y + firstLineRectangle.height - 2, firstLineRectangle.width - 1, 5)
    }
  }
  // draw last line
  drawRectangle(g2d, lastLineRectangle, backgroundColor, borderColor)
  if (backgroundColor != null) {
    g2d.color = backgroundColor
    if (multiline) {
      // clear border between the middle and the last
      g2d.fillRect(lastLineRectangle.x + 1, lastLineRectangle.y - 2, lastLineRectangle.width - 1, 5)
    }
    else {
      val lastMaxX = lastLineRectangle.x + lastLineRectangle.width
      // clear border between the first and the last
      if (firstLineRectangle.x + 1 <= lastMaxX - 1) {
        g2d.fillRect(firstLineRectangle.x + 1, lastLineRectangle.y - 2, lastMaxX - firstLineRectangle.x - 1, 5)
      }
    }
  }
}

private fun getBackgroundColor(current: Boolean): Color? {
  return if (current) {
    if (ColorUtil.isDark(GlobalEditorScheme.getDefaultBackground())) {
      GlobalEditorScheme.getColor(EditorColors.SELECTION_BACKGROUND_COLOR)
    }
    else {
      GlobalEditorScheme.getBackground(EditorColors.SEARCH_RESULT_ATTRIBUTES)
    }
  }
  else {
    GlobalEditorScheme.getBackground(EditorColors.TEXT_SEARCH_RESULT_ATTRIBUTES)
  }
}

private fun getBorderColor(current: Boolean): Color? {
  return if (current) GlobalEditorScheme.getDefaultForeground() else null
}
