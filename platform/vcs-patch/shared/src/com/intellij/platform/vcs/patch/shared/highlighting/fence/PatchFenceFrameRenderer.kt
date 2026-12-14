// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.fence

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.CustomHighlighterOrder
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.editor.FrameRow
import com.intellij.platform.vcs.patch.shared.highlighting.editor.HunkFrame
import org.jetbrains.annotations.ApiStatus
import java.awt.Graphics
import java.awt.Graphics2D

/**
 * Paints the [HunkFrame] of a hunk of a patch in a fence. The range of the highlighter covers the hunk lines.
 * [FILL] fills the frame with the editor background before the backgrounds of the tokens, so the line backgrounds of the hunk show over it.
 * [OUTLINE] draws the outline after the backgrounds of the tokens, so no line background hides it.
 * [highlighterKey] has no attributes. It names the layer, and a split-mode frontend finds the renderer by it with [findByAttributeId].
 */
@ApiStatus.Internal
enum class PatchFenceFrameRenderer(internal val highlighterKey: TextAttributesKey) : CustomHighlighterRenderer {
  FILL(TextAttributesKey.createTextAttributesKey("PATCH_FENCE_HUNK_FILL")) {
    override fun getOrder(): CustomHighlighterOrder = CustomHighlighterOrder.BEFORE_BACKGROUND

    override fun paintFrame(editor: Editor, graphics: Graphics2D, rows: List<FrameRow>, left: Int, right: Int) {
      HunkFrame.paintFill(editor, graphics, rows, left, right, editor.colorsScheme.defaultBackground)
    }
  },
  OUTLINE(TextAttributesKey.createTextAttributesKey("PATCH_FENCE_HUNK_OUTLINE")) {
    override fun getOrder(): CustomHighlighterOrder = CustomHighlighterOrder.AFTER_BACKGROUND

    override fun paintFrame(editor: Editor, graphics: Graphics2D, rows: List<FrameRow>, left: Int, right: Int) {
      HunkFrame.paintOutline(editor, graphics, rows, left, right)
    }
  };

  companion object {
    private val BY_ATTRIBUTE_ID = entries.associateBy { "IJ." + it.highlighterKey.externalName }

    /** Returns the renderer of a highlighter that a split-mode frontend gets with [attributeId], or null for another highlighter. */
    fun findByAttributeId(attributeId: String): PatchFenceFrameRenderer? = BY_ATTRIBUTE_ID[attributeId]
  }

  internal abstract fun paintFrame(editor: Editor, graphics: Graphics2D, rows: List<FrameRow>, left: Int, right: Int)

  override fun paint(editor: Editor, highlighter: RangeHighlighter, graphics: Graphics) {
    val clip = graphics.clipBounds ?: return
    val firstLine = editor.offsetToVisualLine(highlighter.startOffset, false)
    val lastLine = editor.offsetToVisualLine(highlighter.endOffset, true)
    // The rows go one visual line past the clip, so the corners of a cut frame stay out of sight.
    val fromLine = maxOf(firstLine, editor.yToVisualLine(clip.y) - 1)
    val toLine = minOf(lastLine, editor.yToVisualLine(clip.y + clip.height) + 1)
    if (fromLine > toLine) return
    val rows = (fromLine..toLine).map { line ->
      val top = editor.visualLineToY(line)
      FrameRow(null, top, top + editor.lineHeight)
    }
    paintFrame(editor, graphics as Graphics2D, rows, editor.offsetToXY(highlighter.startOffset).x, HunkFrame.rightEdge(editor))
  }
}
