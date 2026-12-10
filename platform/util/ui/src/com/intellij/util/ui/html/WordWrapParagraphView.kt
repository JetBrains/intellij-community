// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.html

import javax.swing.SizeRequirements
import javax.swing.text.Element
import javax.swing.text.html.ParagraphView
import kotlin.math.max

/**
 * The paragraph view of [com.intellij.util.ui.ExtendableHTMLViewFactory.Extensions.WORD_WRAP]. A long word wraps at a
 * character.
 */
internal class WordWrapParagraphView(element: Element) : ParagraphView(element) {
  override fun calculateMinorAxisRequirements(axis: Int, requirements: SizeRequirements?): SizeRequirements =
    (requirements ?: SizeRequirements()).apply {
      minimum = layoutPool.getMinimumSpan(axis).toInt()
      preferred = max(minimum, layoutPool.getPreferredSpan(axis).toInt())
      maximum = Int.MAX_VALUE
      alignment = 0.5f
    }
}
