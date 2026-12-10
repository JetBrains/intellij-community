// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.TextRange
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewRange

/** Hides the glyphs of text ranges. A hidden range keeps its width, and its painter paints over it. */
internal class MarkdownLivePreviewHiddenGlyphs(private val editor: Editor) {
  private var highlighters = emptyList<RangeHighlighter>()

  /** Hides the glyphs of the keys of [painters] and shows the glyphs of all other ranges. */
  fun update(painters: Map<TextRange, CustomHighlighterRenderer?>) {
    val missing = LinkedHashMap(painters)
    val kept = ArrayList<RangeHighlighter>()
    for (highlighter in highlighters) {
      val range = highlighter.textRange
      if (highlighter.isValid && range in missing && missing[range] == highlighter.customRenderer) {
        missing.remove(range)
        kept.add(highlighter)
      }
      else {
        highlighter.dispose()
      }
    }
    for ([range, painter] in missing) {
      val highlighter = editor.markupModel.addRangeHighlighter(
        range.startOffset, range.endOffset, HighlighterLayer.ADDITIONAL_SYNTAX + 1, HIDDEN_GLYPH, HighlighterTargetArea.EXACT_RANGE,
      )
      highlighter.customRenderer = painter
      kept.add(highlighter)
    }
    highlighters = kept
  }

  fun dispose() {
    highlighters.forEach(RangeHighlighter::dispose)
    highlighters = emptyList()
  }
}

/** Whether a caret or a selection of [carets] touches [range]. Both ends count. */
internal fun touches(carets: List<Caret>, range: MarkdownLivePreviewRange): Boolean =
  carets.any { it.selectionStart <= range.endOffset && range.startOffset <= it.selectionEnd }
