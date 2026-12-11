// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.editor.markup.FontSizeEm
import org.jetbrains.annotations.ApiStatus

/**
 * Selects the [TextFonts] of editor text in [EditorFontResolver]: the font families and the font size in em of the text.
 * A key has font families, a font size in em, or both. A key without font families selects the editor fonts at its font size in em.
 * A font size of 1 em is the same as none, so a key never holds it.
 *
 * Two keys are equal when their font families and their font sizes in em are equal.
 * The instances are immutable and safe to use on any thread.
 */
@ApiStatus.Internal
class TextFontsKey private constructor(
  val fontFamilies: FontFamilies?,
  val fontSizeEm: FontSizeEm?,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) {
      return true
    }
    return other is TextFontsKey && fontFamilies == other.fontFamilies && fontSizeEm == other.fontSizeEm
  }

  override fun hashCode(): Int {
    return 31 * fontFamilies.hashCode() + fontSizeEm.hashCode()
  }

  override fun toString(): String {
    return "TextFontsKey[$fontFamilies, $fontSizeEm]"
  }

  companion object {
    /**
     * Returns the key of text with [fontFamilies] and [fontSizeEm].
     * Returns `null` for text with the editor fonts at the editor font size, see [EditorFontResolver.editorFonts].
     */
    @JvmStatic
    fun of(fontFamilies: FontFamilies?, fontSizeEm: FontSizeEm?): TextFontsKey? {
      val size = effectiveSize(fontSizeEm)
      if (fontFamilies == null && size == null) {
        return null
      }
      return TextFontsKey(fontFamilies, size)
    }

    /**
     * Returns the key of text with [fontFamilies] at the editor font size.
     */
    @JvmStatic
    fun of(fontFamilies: FontFamilies): TextFontsKey {
      return TextFontsKey(fontFamilies, null)
    }

    /**
     * Returns [fontSizeEm], or `null` for 1 em.
     */
    @JvmStatic
    fun effectiveSize(fontSizeEm: FontSizeEm?): FontSizeEm? {
      if (fontSizeEm == null || fontSizeEm.value() == 1f) {
        return null
      }
      return fontSizeEm
    }
  }
}
