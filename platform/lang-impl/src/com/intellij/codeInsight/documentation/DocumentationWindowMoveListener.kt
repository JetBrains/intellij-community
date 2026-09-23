// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation

import com.intellij.ui.WindowMoveListener
import java.awt.event.MouseEvent
import java.awt.geom.Point2D
import javax.swing.text.BadLocationException
import javax.swing.text.StyledDocument
import javax.swing.text.html.HTML

internal class DocumentationWindowMoveListener(
  private val pane: DocumentationHintEditorPane,
) : WindowMoveListener(pane) {
  override fun mousePressed(event: MouseEvent) {
    if (isOverContent(event.x, event.y)) return

    super.mousePressed(event)
  }

  fun isOverContent(x: Int, y: Int): Boolean {
    val document = pane.document as StyledDocument
    return hasContentAt(document, x, y) ||
           hasContentAt(document, x + 3, y) ||
           hasContentAt(document, x - 3, y) ||
           hasContentAt(document, x, y + 3) ||
           hasContentAt(document, x, y - 3)
  }

  private fun hasContentAt(document: StyledDocument, x: Int, y: Int): Boolean {
    val element = document.getCharacterElement(pane.viewToModel2D(Point2D.Float(x.toFloat(), y.toFloat())))
    if (element.attributes.getAttribute(HTML.Tag.A) != null) return true

    try {
      val text = document.getText(element.startOffset, element.endOffset - element.startOffset)
      return !text.trim().isEmpty()
    }
    catch (_: BadLocationException) {
      return false
    }
  }
}
