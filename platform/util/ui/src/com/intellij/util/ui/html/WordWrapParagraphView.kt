// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.html

import javax.swing.SizeRequirements
import javax.swing.text.Element
import kotlin.math.max

/**
 * The paragraph view of [com.intellij.util.ui.ExtendableHTMLViewFactory.Extensions.WORD_WRAP]. A long word wraps at a
 * character.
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
    fontLineHeight = paragraphFont()?.let(::fontHeight)
    return (r ?: SizeRequirements()).apply {
      minimum = layoutPool.getMinimumSpan(axis).toInt()
      preferred = max(minimum, layoutPool.getPreferredSpan(axis).toInt())
      maximum = Int.MAX_VALUE
      alignment = 0.5f
    }
  }
}
