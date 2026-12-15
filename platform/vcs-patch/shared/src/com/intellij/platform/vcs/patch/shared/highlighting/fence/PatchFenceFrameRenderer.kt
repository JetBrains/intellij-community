// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.fence

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.markup.CustomHighlighterOrder
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.editor.FrameRow
import com.intellij.platform.vcs.patch.shared.highlighting.editor.HunkFrame
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import org.jetbrains.annotations.ApiStatus
import java.awt.Graphics
import java.awt.Graphics2D

/**
 * Paints the [HunkFrame] of a hunk of a patch in a fence. The range of a [FILL] or an [OUTLINE] highlighter covers the hunk lines.
 * [FILL] fills the frame with the editor background before the backgrounds of the tokens.
 * It also paints the row of each line in the range of a row highlighter, inside the frame.
 * [OUTLINE] draws the outline after the backgrounds of the tokens, so no token background hides it.
 * A row highlighter, such as [ROWS_ADDED], covers a run of hunk lines of its [rowKind]. It paints nothing itself.
 * [highlighterKey] has no attributes. It names the layer, and a split-mode frontend finds the renderer by it with [findByAttributeId].
 */
@ApiStatus.Internal
enum class PatchFenceFrameRenderer(val highlighterKey: TextAttributesKey, internal val rowKind: HunkLineKind? = null) : CustomHighlighterRenderer {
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
  },
  ROWS_ADDED(TextAttributesKey.createTextAttributesKey("PATCH_FENCE_ROWS_ADDED"), HunkLineKind.ADDED),
  ROWS_REMOVED(TextAttributesKey.createTextAttributesKey("PATCH_FENCE_ROWS_REMOVED"), HunkLineKind.REMOVED),
  ROWS_CHANGED(TextAttributesKey.createTextAttributesKey("PATCH_FENCE_ROWS_CHANGED"), HunkLineKind.CHANGED);

  companion object {
    private val BY_ATTRIBUTE_ID = entries.associateBy { "IJ." + it.highlighterKey.externalName }

    /** Returns the renderer of a highlighter that a split-mode frontend gets with [attributeId], or null for another highlighter. */
    fun findByAttributeId(attributeId: String): PatchFenceFrameRenderer? = BY_ATTRIBUTE_ID[attributeId]

    /** Returns the row renderer of [kind], or null for a context line, which has no row. */
    internal fun ofKind(kind: HunkLineKind): PatchFenceFrameRenderer? = when (kind) {
      HunkLineKind.CONTEXT -> null
      HunkLineKind.ADDED -> ROWS_ADDED
      HunkLineKind.REMOVED -> ROWS_REMOVED
      HunkLineKind.CHANGED -> ROWS_CHANGED
    }
  }

  /** Paints the frame of [rows]. A row renderer paints nothing. */
  internal open fun paintFrame(editor: Editor, graphics: Graphics2D, rows: List<FrameRow>, left: Int, right: Int) {}

  override fun paint(editor: Editor, highlighter: RangeHighlighter, graphics: Graphics) {
    if (rowKind != null) return
    val clip = graphics.clipBounds ?: return
    val firstLine = editor.offsetToVisualLine(highlighter.startOffset, false)
    val lastLine = editor.offsetToVisualLine(highlighter.endOffset, true)
    // The rows go one visual line past the clip, so the corners of a cut frame stay out of sight.
    val fromLine = maxOf(firstLine, editor.yToVisualLine(clip.y) - 1)
    val toLine = minOf(lastLine, editor.yToVisualLine(clip.y + clip.height) + 1)
    if (fromLine > toLine) return
    val kinds = if (this == FILL) rowKinds(editor, highlighter) else emptyMap()
    val rows = (fromLine..toLine).map { line ->
      val top = editor.visualLineToY(line)
      FrameRow(kinds[line], top, top + editor.lineHeight)
    }
    paintFrame(editor, graphics as Graphics2D, rows, editor.offsetToXY(highlighter.startOffset).x, HunkFrame.rightEdge(editor))
  }

  /** Returns the hunk line kind of each visual line of the row highlighters in the range of [highlighter]. */
  private fun rowKinds(editor: Editor, highlighter: RangeHighlighter): Map<Int, HunkLineKind> {
    val kinds = HashMap<Int, HunkLineKind>()
    (editor.markupModel as MarkupModelEx).processRangeHighlightersOverlappingWith(highlighter.startOffset, highlighter.endOffset) { row ->
      val kind = (row.customRenderer as? PatchFenceFrameRenderer)?.rowKind
      if (kind != null) {
        val first = editor.offsetToVisualLine(row.startOffset, false)
        val last = editor.offsetToVisualLine(row.endOffset, true)
        for (line in first..last) kinds[line] = kind
      }
      true
    }
    return kinds
  }
}
