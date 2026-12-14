// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.markup.CustomHighlighterOrder
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolder
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import java.awt.Graphics
import java.awt.Graphics2D

/**
 * Paints the hunk lines in the editor of a patch file as one rounded [HunkFrame] for each run of hunk lines.
 * The block looks like the background of a Markdown code fence, with an outline.
 *
 * A run is a sequence of visual lines whose document lines have a hunk line kind by [PatchEditorHighlighter.hunkLineKindAt].
 * The block takes the background of [PatchHighlighterColors.CONTEXT_LINE].
 * An added, a removed or a changed line paints its own background over the block, inside the rounded shape.
 *
 * In an editor with this renderer, the [PatchEditorHighlighter] gives no line background.
 * Otherwise the background of a text piece would go past the rounded right side.
 * Another editor of a patch file, for example a diff viewer of a patch file, keeps the line backgrounds of the highlighter.
 *
 * The renderer reads the segments of the highlighter. They need no read lock, so the renderer works during painting.
 */
@ApiStatus.Internal
object PatchHunkBackground : CustomHighlighterRenderer {
  private val PAINTED = Key.create<Boolean>("patch.hunk.background.painted")

  /** Adds the renderer to [editor]. */
  @RequiresEdt
  fun install(editor: EditorEx) {
    editor.putUserData(PAINTED, true)
    (editor.highlighter as? PatchEditorHighlighter)?.setLineBackgrounds(false)
    val markupModel = editor.markupModel as MarkupModelEx
    markupModel.addRangeHighlighterAndChangeAttributes(
      null as TextAttributesKey?, 0, editor.document.textLength, HighlighterLayer.FIRST, HighlighterTargetArea.LINES_IN_RANGE, false,
    ) {
      it.customRenderer = this
      it.isGreedyToLeft = true
      it.isGreedyToRight = true
    }
  }

  /** Returns true when the editor of [client] paints the line backgrounds with this renderer. */
  fun isPaintedIn(client: HighlighterClient): Boolean = (client as? UserDataHolder)?.getUserData(PAINTED) == true

  override fun getOrder(): CustomHighlighterOrder = CustomHighlighterOrder.BEFORE_BACKGROUND

  override fun paint(editor: Editor, highlighter: RangeHighlighter, graphics: Graphics) {
    val patchHighlighter = (editor as? EditorEx)?.highlighter as? PatchEditorHighlighter ?: return
    if (patchHighlighter.hasLineBackgrounds) return
    val clip = graphics.clipBounds ?: return
    val document = editor.document
    val lastLine = editor.offsetToVisualLine(document.textLength, false)
    // The lines go one visual line past the clip, so the corners of a cut block stay out of sight.
    val fromLine = maxOf(0, editor.yToVisualLine(clip.y) - 1)
    val toLine = minOf(lastLine, editor.yToVisualLine(clip.y + clip.height) + 1)
    val right = HunkFrame.rightEdge(editor)
    val run = ArrayList<FrameRow>()
    var runStart = 0
    for (line in fromLine..toLine + 1) {
      val kind = if (line <= toLine) lineKind(editor, patchHighlighter, line) else null
      if (kind != null) {
        if (run.isEmpty()) runStart = HunkFrame.visualLineStart(editor, line)
        run += FrameRow(kind, editor.visualLineToY(line), editor.visualLineToY(line) + editor.lineHeight)
        continue
      }
      if (run.isNotEmpty()) {
        paintRun(editor, graphics as Graphics2D, run, runStart, right)
        run.clear()
      }
    }
  }

  private fun paintRun(editor: Editor, graphics: Graphics2D, run: List<FrameRow>, start: Int, right: Int) {
    val left = editor.offsetToXY(editor.document.getLineStartOffset(editor.document.getLineNumber(start))).x
    val fill = editor.colorsScheme.getAttributes(PatchHighlighterColors.CONTEXT_LINE)?.backgroundColor
    HunkFrame.paintFill(editor, graphics, run, left, right, fill, lineBackgrounds = true)
    HunkFrame.paintOutline(editor, graphics, run, left, right)
  }

  /** Returns the hunk line kind of the document line of the visual [line], or null for a line outside a hunk. */
  private fun lineKind(editor: Editor, highlighter: PatchEditorHighlighter, line: Int): HunkLineKind? {
    val document = editor.document
    val lineStart = document.getLineStartOffset(document.getLineNumber(HunkFrame.visualLineStart(editor, line)))
    return highlighter.hunkLineKindAt(lineStart)
  }
}
