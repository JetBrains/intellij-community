// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.toTextRange
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors

/** Replaces a list marker with its bullet, painted in the list marker color of the editor scheme. */
internal class MarkdownLivePreviewBulletRenderer : MarkdownLivePreviewElementRenderer {
  override fun presentation(spec: MarkdownLivePreviewSpec): List<MarkdownLivePreviewFold> {
    val bullet = spec as MarkdownLivePreviewSpec.Bullet
    return listOf(MarkdownLivePreviewTextFold(
      bullet.range.toTextRange(),
      bullet.placeholderText,
      placeholderAttributes = MarkdownHighlighterColors.LIST_MARKER,
    ))
  }

  override fun documentChanged() = Unit
  override fun reconcile(presentation: MarkdownLivePreviewPresentation?) = Unit
  override fun dispose() = Unit
}
