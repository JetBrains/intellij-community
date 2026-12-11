// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.markup

import org.jetbrains.annotations.ApiStatus

/**
 * The font size of editor text in em, where 1 em is the editor font size.
 * For example, text of 2 em is twice as big as the editor text.
 * Set it with [TextAttributes.setFontSizeEm] on the attributes that a highlighter forces, see `MarkupModel.addRangeHighlighter`.
 * Other sources of attributes, such as a color scheme key and an editor highlighter, do not support the font size in em yet.
 * Their font size in em has no effect.
 * The persistent forms of the attributes do not keep the font size in em.
 *
 * When several highlighters force a font size on the same text, the highlighter on the highest layer gives the size of the text.
 * For highlighters on one layer, the size that wins is not defined.
 *
 * A highlighter that forces a size above 1 em makes the logical lines of its text taller.
 * Each visual line of such a logical line gets the extra height of the largest size that a highlighter forces on the line.
 * A higher highlighter with a smaller size on the same text does not reduce that height, so the line can be taller than its text.
 * The text keeps the baseline of its line, and a bigger font reaches above and below the text row.
 * A size below 1 em makes the text smaller and keeps the line height.
 *
 * Two values are equal when their sizes in em are equal.
 * The instances are immutable and safe to use on any thread.
 */
@ApiStatus.Experimental
@ApiStatus.NonExtendable
interface FontSizeEm {
  /**
   * Returns the size in em, for example 2 for text twice as big as the editor text.
   */
  fun value(): Float

  companion object {
    /**
     * The smallest font size, in em.
     */
    const val MIN_VALUE: Float = 0.25f

    /**
     * The biggest font size, in em.
     */
    const val MAX_VALUE: Float = 8f

    /**
     * Returns the font size of [value] em.
     *
     * @throws IllegalArgumentException if [value] is not between [MIN_VALUE] and [MAX_VALUE]
     */
    @JvmStatic
    fun of(value: Float): FontSizeEm {
      return FontSizeEmImpl.create(value)
    }
  }
}
