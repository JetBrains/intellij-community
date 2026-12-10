// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.TextRange
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.toTextRange
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.jetbrains.annotations.ApiStatus
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D

/** Hides the glyph of each list marker that no caret touches and paints its bullet over it. The marker keeps its width. */
internal class MarkdownLivePreviewBulletRenderer(private val editor: Editor) : MarkdownLivePreviewElementRenderer {
  private val hiddenMarkers = MarkdownLivePreviewHiddenGlyphs(editor)

  override fun presentation(spec: MarkdownLivePreviewSpec): List<MarkdownLivePreviewFold> = emptyList()
  override fun documentChanged() = Unit

  override fun reconcile(presentation: MarkdownLivePreviewPresentation?) {
    val carets = editor.caretModel.allCarets
    val bullets = LinkedHashMap<TextRange, CustomHighlighterRenderer?>()
    for (element in presentation?.elements.orEmpty()) {
      val spec = element.spec as? MarkdownLivePreviewSpec.Bullet ?: continue
      if (!touches(carets, spec.range)) bullets[spec.range.toTextRange()] = MarkdownLivePreviewBulletPainter(spec.placeholderText)
    }
    hiddenMarkers.update(bullets)
  }

  override fun dispose() = hiddenMarkers.dispose()
}

/** Paints [glyph] at the start of a hidden list marker in the list marker attributes of the editor scheme. */
@ApiStatus.Internal
data class MarkdownLivePreviewBulletPainter(val glyph: String) : CustomHighlighterRenderer {
  override fun paint(editor: Editor, highlighter: RangeHighlighter, graphics: Graphics) {
    if (editor.isDisposed || !highlighter.isValid || editor.foldingModel.isOffsetCollapsed(highlighter.startOffset)) return
    val scheme = editor.colorsScheme
    val attributes = scheme.getAttributes(MarkdownHighlighterColors.LIST_MARKER)
    val start = editor.offsetToXY(highlighter.startOffset, true, false)
    val child = graphics.create() as? Graphics2D ?: return
    try {
      child.font = EditorUtil.fontForChar(glyph[0], attributes?.fontType ?: Font.PLAIN, editor).font
      child.color = attributes?.foregroundColor ?: scheme.defaultForeground
      child.drawString(glyph, start.x, start.y + editor.ascent)
    }
    finally {
      child.dispose()
    }
  }
}
