// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.util

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.CustomFoldRegionRenderer
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.IntPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage

/**
 * Line numbers start at zero. Preview ranges include the end line; diff ranges exclude it.
 * Heights and Y coordinates use pixels. The 80-pixel and 300-pixel previews represent a heading and a taller block.
 */
@TestApplication
internal class DiffPreviewPaintingTest {
  @Test
  fun `empty change before a preview heading stays a point`() = forBothSides { left, right, deleted ->
    val emptyEditor = if (deleted) right else left
    val changedEditor = if (deleted) left else right
    addPreview(emptyEditor, 1, 1, 80)
    addPreview(changedEditor, 1, 1, 300)

    // Line 0 is ordinary text. The change starts one line height below the top and spans the 300-pixel preview.
    assertPolygon(left, right, deleted, 1, emptyEditor.lineHeight, 1, 2,
                  changedEditor.lineHeight, changedEditor.lineHeight + 300)
  }

  @Test
  fun `empty change at the first preview heading stays a point`() = forBothSides { left, right, deleted ->
    val emptyEditor = if (deleted) right else left
    val changedEditor = if (deleted) left else right
    addPreview(emptyEditor, 0, 0, 80)
    addPreview(changedEditor, 0, 0, 300)

    // At the first line, the empty marker uses Y = 1 for its border. The changed preview spans Y = 0 to 300.
    assertPolygon(left, right, deleted, 0, 1, 0, 1, 0, 300)
  }

  @Test
  fun `empty change after a preview uses its full height`() = forBothSides { left, right, deleted ->
    val emptyEditor = if (deleted) right else left
    val changedEditor = if (deleted) left else right
    addPreview(emptyEditor, 0, 1, 200)
    addPreview(emptyEditor, 2, 2, 80)
    addPreview(changedEditor, 0, 1, 200)
    addPreview(changedEditor, 2, 2, 300)

    // Lines 0 and 1 form one 200-pixel preview. The next change starts at Y = 200 and ends at 200 + 300 = 500.
    val range = DiffDrawUtil.getGutterMarkerPaintRange(emptyEditor, 2, 2)
    assertEquals(200, range.y1)
    assertEquals(200, range.y2)
    assertPolygon(left, right, deleted, 2, 200, 2, 3, 200, 500)
  }

  @Test
  fun `change spanning preview blocks includes the last block height`() = withEditors { editor, _ ->
    addPreview(editor, 0, 0, 80)
    addPreview(editor, 1, 2, 300)
    // The inlay adds 40 pixels below the second preview. Its 10-pixel width supplies a valid size for this vertical test.
    editor.inlayModel.addBlockElement(editor.document.getLineEndOffset(2), true, false, 0,
                                      object : EditorCustomElementRenderer {
                                        override fun calcWidthInPixels(inlay: Inlay<*>): Int = 10
                                        override fun calcHeightInPixels(inlay: Inlay<*>): Int = 40
                                      })!!

    // The previews end at 80 + 300 = 380. Including the inlay moves the boundary to 380 + 40 = 420.
    assertEquals(380, DiffDrawUtil.lineToY(editor, 2, false, false))
    assertEquals(420, DiffDrawUtil.lineToY(editor, 2, false, true))
    val range = DiffDrawUtil.getGutterMarkerPaintRange(editor, 0, 3)
    assertEquals(0, range.y1)
    assertEquals(380, range.y2)
  }

  @Test
  fun `empty change at the end uses the last preview height`() {
    for (text in listOf("heading", "heading\n")) {
      withEditors(text) { editor, _ ->
        addPreview(editor, 0, 0, 80)
        // The boundary before line 1 follows the 80-pixel preview, with or without a trailing newline.
        val range = DiffDrawUtil.getGutterMarkerPaintRange(editor, 1, 1)
        assertEquals(80, range.y1)
        assertEquals(80, range.y2)
      }
    }
  }

  @Test
  fun `ordinary lines keep their marker boundaries`() = withEditors { editor, _ ->
    val height = editor.lineHeight
    // The range [1, 3) covers two ordinary lines. Its boundaries sit one and three line heights below the top.
    val range = DiffDrawUtil.getGutterMarkerPaintRange(editor, 1, 3)
    assertEquals(height, range.y1)
    assertEquals(3 * height, range.y2)
    // The empty range [2, 2) has both boundaries at two line heights below the top.
    val emptyRange = DiffDrawUtil.getGutterMarkerPaintRange(editor, 2, 2)
    assertEquals(2 * height, emptyRange.y1)
    assertEquals(2 * height, emptyRange.y2)
  }

  private fun forBothSides(action: (Editor, Editor, Boolean) -> Unit) {
    for (deleted in listOf(false, true)) {
      withEditors { left, right -> action(left, right, deleted) }
    }
  }

  private fun assertPolygon(
    left: Editor, right: Editor, deleted: Boolean,
    emptyLine: Int, emptyY: Int, startLine: Int, endLine: Int, startY: Int, endY: Int,
  ) {
    // The visible range covers the full 1000-pixel height of the comparison image.
    val handler = DiffDividerDrawUtil.DividerPaintableHandlerImpl(left, right, IntPair(0, 1000))
    val type = if (deleted) TextDiffType.DELETED else TextDiffType.INSERTED
    if (deleted) handler.process(startLine, endLine, emptyLine, emptyLine, type)
    else handler.process(emptyLine, emptyLine, startLine, endLine, type)
    val color = TextDiffType.MODIFIED.getColor(right)
    val expected = if (deleted) {
      DiffDividerDrawUtil.DividerPolygon(startY, emptyY, endY, emptyY, color, null, false)
    }
    else {
      DiffDividerDrawUtil.DividerPolygon(emptyY, startY, emptyY, endY, color, null, false)
    }
    assertArrayEquals(paint(expected), paint(handler.polygons.single()))
  }

  private fun paint(polygon: DiffDividerDrawUtil.DividerPolygon): IntArray {
    // The 40-pixel width gives the connector room to curve. The 1000-pixel height contains every tested boundary.
    val image = BufferedImage(40, 1000, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      polygon.paint(graphics, image.width, true)
    }
    finally {
      graphics.dispose()
    }
    return image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
  }

  private fun addPreview(editor: Editor, startLine: Int, endLine: Int, height: Int) {
    editor.foldingModel.runBatchFoldingOperation {
      editor.foldingModel.addCustomLinesFolding(startLine, endLine, object : CustomFoldRegionRenderer {
        // The fixed 100-pixel width supplies a valid preview size; these tests check vertical coordinates.
        override fun calcWidthInPixels(region: CustomFoldRegion): Int = 100
        override fun calcHeightInPixels(region: CustomFoldRegion): Int = height
        override fun paint(region: CustomFoldRegion, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) = Unit
      })!!
    }
  }

  private fun withEditors(text: String = "one\ntwo\nthree\nfour", action: (Editor, Editor) -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val left = factory.createEditor(factory.createDocument(text))
      val right = factory.createEditor(factory.createDocument(text))
      try {
        action(left, right)
      }
      finally {
        factory.releaseEditor(right)
        factory.releaseEditor(left)
      }
    }
  }
}
