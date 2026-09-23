// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.openapi.actionSystem.ex.ActionButtonLook
import com.intellij.openapi.util.TextRange
import com.intellij.util.ui.JBUI
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.Shape
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JEditorPane
import javax.swing.text.Highlighter
import javax.swing.text.JTextComponent
import kotlin.math.roundToInt

internal fun JEditorPane.installBackLinkHover() {
  val hover = BackLinkHover(this)
  addMouseListener(hover)
  addMouseMotionListener(hover)
  addPropertyChangeListener("document") { hover.reset() }
}

private class BackLinkHover(private val pane: JEditorPane) : MouseAdapter() {
  private var highlight: Any? = null

  override fun mouseMoved(e: MouseEvent) {
    update(backLink(pane)?.takeIf { hoverBounds(pane, it)?.contains(e.point) == true })
  }

  override fun mousePressed(e: MouseEvent) {
    update(null)
  }

  override fun mouseExited(e: MouseEvent) {
    update(null)
  }

  fun reset() {
    highlight?.let(pane.highlighter::removeHighlight)
    highlight = null
  }

  private fun update(link: TextRange?) {
    if ((link != null) == (highlight != null)) return
    reset()
    highlight = link?.let { pane.highlighter.addHighlight(it.startOffset, it.endOffset, BackLinkHoverPainter) }
    (link ?: backLink(pane))?.let { hoverBounds(pane, it) }?.let(pane::repaint)
  }
}

private fun backLink(c: JTextComponent): TextRange? = DocumentationHtmlUtil.findLink(c.document, DisplayedContent.BACK_LINK)

private object BackLinkHoverPainter : Highlighter.HighlightPainter {
  override fun paint(g: Graphics, p0: Int, p1: Int, bounds: Shape, c: JTextComponent) {
    val link = TextRange(p0, p1).takeIf { it == backLink(c) } ?: return
    val rect = hoverBounds(c, link) ?: return
    ActionButtonLook.SYSTEM_LOOK.paintLookBackground(g, rect, JBUI.CurrentTheme.ActionButton.hoverBackground())
  }
}

private fun hoverBounds(c: JTextComponent, link: TextRange): Rectangle? {
  val start = c.modelToView2D(link.startOffset) ?: return null
  val end = c.modelToView2D(link.endOffset) ?: return null
  val size = JBUI.scale(PopupLayoutConstraints.TOOLBAR_BUTTON_HOVER_SIZE)
  val center = Point(((start.x + end.x) / 2).roundToInt(), start.centerY.roundToInt())
  return Rectangle(center.x - size / 2, center.y - size / 2, size, size)
}
