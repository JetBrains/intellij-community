// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Rectangle

@Suppress("SuspiciousPackagePrivateAccess")
@TestApplication
internal class InlayRepaintAreaTest {
  @Test
  fun `inline and after-line-end inlays on a visible line repaint their exact bounds`(): Unit = timeoutRunBlocking {
    withEditor("a\nbcd\ne") { editor ->
      val lineStart = editor.document.getLineStartOffset(1)
      val inline = editor.inlayModel.addInlineElement(lineStart + 1, FixedSizeRenderer())!!
      val lineEnd = editor.inlayModel.addAfterLineEndElement(lineStart, false, FixedSizeRenderer())
      val visibleArea = visualLinesArea(editor, 1, 1)

      assertThat(repaintArea(inline, visibleArea)).isEqualTo(inline.bounds)
      assertThat(repaintArea(lineEnd, visibleArea)).isEqualTo(lineEnd.bounds)
    }
  }

  @Test
  fun `inline and after-line-end inlays outside the visible lines repaint nothing`(): Unit = timeoutRunBlocking {
    withEditor("a\nbcd\ne") { editor ->
      val lineStart = editor.document.getLineStartOffset(1)
      val inline = editor.inlayModel.addInlineElement(lineStart + 1, FixedSizeRenderer())!!
      val lineEnd = editor.inlayModel.addAfterLineEndElement(lineStart, false, FixedSizeRenderer())
      val visibleArea = visualLinesArea(editor, 2, 2)

      assertThat(repaintArea(inline, visibleArea)).isNull()
      assertThat(repaintArea(lineEnd, visibleArea)).isNull()
      assertThat(repaintArea(inline, Rectangle())).isNull()
    }
  }

  @Test
  fun `inline inlay at a wrap repaints when either visual line is visible`(): Unit = timeoutRunBlocking {
    withEditor("abc def") { editor ->
      editor.customWrapModel.runBatchMutation { addWrap(4) }
      val inline = editor.inlayModel.addInlineElement(4, FixedSizeRenderer())!!

      assertThat(repaintArea(inline, visualLinesArea(editor, 0, 0))).isEqualTo(inline.bounds)
      assertThat(repaintArea(inline, visualLinesArea(editor, 1, 1))).isEqualTo(inline.bounds)
    }
  }

  @Test
  fun `block inlay repaints its bounds over the full width only when visible`(): Unit = timeoutRunBlocking {
    withEditor("a\nb\nc") { editor ->
      val lineStart = editor.document.getLineStartOffset(1)
      val block = editor.inlayModel.addBlockElement(lineStart, false, true, 0, FixedSizeRenderer())
      val bounds = block.bounds!!
      val fullWidthBounds = Rectangle(bounds.x, bounds.y, editor.contentComponent.width, bounds.height)

      assertThat(repaintArea(block, visualLinesArea(editor, 0, 1))).isEqualTo(fullWidthBounds)
      assertThat(repaintArea(block, visualLinesArea(editor, 2, 2))).isNull()
    }
  }

  @Test
  fun `folded inline inlay repaints nothing`(): Unit = timeoutRunBlocking {
    withEditor("a\nbcd\ne") { editor ->
      val inline = editor.inlayModel.addInlineElement(editor.document.getLineStartOffset(1) + 1, FixedSizeRenderer())!!
      editor.foldingModel.runBatchFoldingOperation {
        editor.foldingModel.addFoldRegion(1, editor.document.getLineEndOffset(1), "...")!!.isExpanded = false
      }

      assertThat(repaintArea(inline, visualLinesArea(editor, 0, 1))).isNull()
    }
  }

  private fun repaintArea(inlay: Inlay<*>, visibleArea: Rectangle): Rectangle? {
    return (inlay as EditorInlay<*>).getRepaintArea(visibleArea)
  }

  private fun visualLinesArea(editor: EditorImpl, firstLine: Int, lastLine: Int): Rectangle {
    val startY = editor.visualLineToYRange(firstLine)[0]
    val endY = editor.visualLineToYRange(lastLine)[1]
    return Rectangle(0, startY, editor.contentComponent.width, endY - startY)
  }

  private suspend fun withEditor(text: String, action: (EditorImpl) -> Unit) {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(DocumentImpl(text, true)) as EditorImpl
      try {
        editor.contentComponent.setSize(500, 300)
        action(editor)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }

  private class FixedSizeRenderer : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
      return 10
    }

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
      return 30
    }
  }
}
