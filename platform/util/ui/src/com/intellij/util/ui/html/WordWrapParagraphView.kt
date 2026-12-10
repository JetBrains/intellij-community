// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.html

import javax.swing.SizeRequirements
import javax.swing.text.Element
import javax.swing.text.html.CSS
import kotlin.math.max

/**
 * The paragraph view of [com.intellij.util.ui.ExtendableHTMLViewFactory.Extensions.WORD_WRAP]. A long word wraps at a
 * character.
 *
 * Only a paragraph with a CSS size on the axis uses the Swing calculation, because that size replaces the calculated
 * one. The minimum stays 0, so a narrower pane makes the paragraph narrower.
 *
 * The rows align by the alignment of the paragraph, for example by its CSS `text-align`, as in a Swing paragraph.
 */
internal class WordWrapParagraphView(element: Element) : ParagraphViewEx(element) {
  /** Gives the alignment to the rows too. The rows of [ParagraphViewEx] align by [justification]. */
  override fun setJustification(j: Int) {
    super.setJustification(j)
    justification = j
  }

  override fun calculateMinorAxisRequirements(axis: Int, r: SizeRequirements?): SizeRequirements {
    val cssSize = if (axis == X_AXIS) CSS.Attribute.WIDTH else CSS.Attribute.HEIGHT
    if (attributes.getAttribute(cssSize) != null) {
      return super.calculateMinorAxisRequirements(axis, r).apply { minimum = 0 }
    }
    fontLineHeight = paragraphFont()?.let(::fontHeight)
    return (r ?: SizeRequirements()).apply {
      minimum = layoutPool.getMinimumSpan(axis).toInt()
      preferred = max(minimum, layoutPool.getPreferredSpan(axis).toInt())
      maximum = Int.MAX_VALUE
      alignment = 0.5f
    }
  }
}
