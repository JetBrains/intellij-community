// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.ComplementaryFontsRegistry
import com.intellij.openapi.editor.impl.FontFamilyService
import com.intellij.openapi.editor.impl.FontInfo
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.toTextRange
import org.jetbrains.annotations.ApiStatus
import java.awt.Font
import kotlin.math.roundToInt

/**
 * Lays out the code fences of the [MarkdownLivePreviewSpec.CodeFenceLayout] specs like the blocks of the HTML preview.
 * While no caret touches a fence, its opening marker shows no glyphs but keeps its width, so the language is the header of the code.
 * An invisible inline inlay at the start of each code line reserves the width of the opening marker, so the code starts under the language.
 * A caret in the fence shows the marker and changes no inlay, so the text stays in place.
 * The inlay of a code line belongs to the text before it, so a caret at the line start stays after the padding.
 */
internal class MarkdownLivePreviewCodeFenceLayoutRenderer(private val editor: EditorEx) : MarkdownLivePreviewElementRenderer {
  private val paddings = ArrayList<Inlay<MarkdownLivePreviewCodePaddingInlayRenderer>>()
  private var hiddenMarkers = emptyList<RangeHighlighter>()

  override fun presentation(spec: MarkdownLivePreviewSpec): List<MarkdownLivePreviewFold> = emptyList()

  override fun documentChanged() = Unit

  @RequiresEdt
  override fun reconcile(presentation: MarkdownLivePreviewPresentation?) {
    val layouts = presentation?.elements.orEmpty().mapNotNull { it.spec as? MarkdownLivePreviewSpec.CodeFenceLayout }
    reconcilePaddings(layouts)
    reconcileHiddenMarkers(layouts)
  }

  private fun reconcilePaddings(layouts: List<MarkdownLivePreviewSpec.CodeFenceLayout>) {
    val text = editor.document.immutableCharSequence
    // The value is the opening marker of the fence of the code line.
    val wanted = LinkedHashMap<Int, String>()
    for (layout in layouts) {
      val marker = layout.openingMarker.toTextRange().subSequence(text).toString()
      layout.codeStarts.forEach { wanted[it] = marker }
    }
    // An inlay with another marker is obsolete. Its offset stays wanted, so the loop below adds the right inlay.
    val obsolete = paddings.filter { inlay ->
      val kept = inlay.isValid && wanted[inlay.offset] == inlay.renderer.marker
      if (kept) wanted.remove(inlay.offset)
      !kept
    }
    val changeCount = obsolete.size + wanted.size
    if (changeCount == 0) return
    editor.inlayModel.execute(changeCount > INLAY_BATCH_THRESHOLD) {
      obsolete.forEach(Disposer::dispose)
      paddings.removeAll(obsolete.toSet())
      for ([offset, marker] in wanted) {
        paddings += editor.inlayModel.addInlineElement(offset, true, MarkdownLivePreviewCodePaddingInlayRenderer(editor, marker)) ?: continue
      }
    }
  }

  private fun reconcileHiddenMarkers(layouts: List<MarkdownLivePreviewSpec.CodeFenceLayout>) {
    val carets = editor.caretModel.allCarets
    val missing = LinkedHashSet<TextRange>()
    for (layout in layouts) {
      (val startOffset, val endOffset) = layout.range
      if (carets.any { it.selectionStart <= endOffset && startOffset <= it.selectionEnd }) continue
      missing.add(layout.openingMarker.toTextRange())
    }
    val kept = ArrayList<RangeHighlighter>()
    for (highlighter in hiddenMarkers) {
      if (highlighter.isValid && missing.remove(highlighter.textRange)) kept.add(highlighter) else highlighter.dispose()
    }
    for (range in missing) {
      kept += editor.markupModel.addRangeHighlighter(
        range.startOffset, range.endOffset, HighlighterLayer.ADDITIONAL_SYNTAX + 1, HIDDEN_GLYPH, HighlighterTargetArea.EXACT_RANGE,
      )
    }
    hiddenMarkers = kept
  }

  override fun dispose() {
    paddings.forEach(Disposer::dispose)
    paddings.clear()
    hiddenMarkers.forEach(RangeHighlighter::dispose)
    hiddenMarkers = emptyList()
  }
}

/** Reserves the width of the opening [marker] of a code fence in the code font before one code line. */
@ApiStatus.Internal
class MarkdownLivePreviewCodePaddingInlayRenderer internal constructor(
  private val editor: Editor,
  internal val marker: String,
) : EditorCustomElementRenderer {
  override fun calcWidthInPixels(inlay: Inlay<*>): Int {
    val preferences = editor.colorsScheme.fontPreferences
    val font = ComplementaryFontsRegistry.getFamilyFontInfo(
      LIVE_PREVIEW_CODE_FONT_FAMILY,
      Font.PLAIN,
      preferences.getSize2D(preferences.fontFamily),
      preferences.useLigatures() && FontFamilyService.isMonospaced(LIVE_PREVIEW_CODE_FONT_FAMILY),
      preferences.letterSpacing,
      FontInfo.getFontRenderContext(editor.contentComponent),
    )
    return marker.sumOf { font.charWidth2D(it.code).toDouble() }.roundToInt()
  }
}
