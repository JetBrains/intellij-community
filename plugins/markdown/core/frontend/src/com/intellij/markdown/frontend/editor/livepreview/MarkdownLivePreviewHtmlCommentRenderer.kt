// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.openapi.editor.ex.EditorEx
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.toTextRange
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors

/**
 * Replaces an HTML comment with `<!--...-->`, painted in the comment color of the editor scheme.
 * The code folds inside a concealed comment stay expanded.
 */
internal class MarkdownLivePreviewHtmlCommentRenderer(private val editor: EditorEx) : MarkdownLivePreviewElementRenderer {
  override fun presentation(spec: MarkdownLivePreviewSpec): List<MarkdownLivePreviewFold> {
    val comment = spec as MarkdownLivePreviewSpec.HtmlComment
    return listOf(MarkdownLivePreviewTextFold(comment.range.toTextRange(), "<!--...-->", placeholderAttributes = MarkdownHighlighterColors.COMMENT))
  }

  override fun documentChanged() = Unit

  override fun reconcile(presentation: MarkdownLivePreviewPresentation?) {
    val foldingModel = editor.foldingModel
    val collapsed = presentation?.elements.orEmpty()
      .filter { it.spec is MarkdownLivePreviewSpec.HtmlComment }
      .flatMap { element ->
        val comment = element.spec.range.toTextRange()
        val regions = foldingModel.getRegionsOverlappingWith(comment.startOffset, comment.endOffset)
        if (regions.none { it.shouldNeverExpand() && it.textRange == comment }) emptyList()
        else regions.filter { !it.isExpanded && !it.shouldNeverExpand() && comment.contains(it.textRange) }
      }
    if (collapsed.isEmpty()) return
    foldingModel.runBatchFoldingOperation({ collapsed.forEach { it.isExpanded = true } }, false, false)
  }

  override fun dispose() = Unit
}
