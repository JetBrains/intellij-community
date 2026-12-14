// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.util.LayeredTextAttributes
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/** A contiguous range of the text with one token type and one [style]. */
@ApiStatus.Internal
class Piece(
  val start: Int,
  val end: Int,
  val tokenType: IElementType?,
  val style: PieceStyle,
) {
  val attributes: TextAttributes
    get() = style.attributes

  val keys: Array<TextAttributesKey>
    get() = style.keys
}

/**
 * The attributes and the keys of a [Piece].
 * [remap] computes the attributes again from the keys, so a change of the color scheme needs no lex.
 * With [backgroundUnder], the first key of [keys] is a line background under the attributes of the other keys.
 */
@ApiStatus.Internal
class PieceStyle(
  attributes: TextAttributes,
  val keys: Array<TextAttributesKey>,
  private val backgroundUnder: Boolean = false,
) {
  @Volatile
  var attributes: TextAttributes = attributes
    private set

  /**
   * Sets the attributes from the keys in [scheme].
   * A language highlighter derives the attributes of a token from its keys, so the result is equal to a new lex.
   */
  internal fun remap(scheme: EditorColorsScheme) {
    attributes =
      if (backgroundUnder) TextAttributes.merge(backgroundAttributes(scheme, keys[0]), attributesOf(scheme, keys.copyOfRange(1, keys.size)))
      else attributesOf(scheme, keys)
  }

  internal companion object {
    /** Returns the attributes of the line background [key] in [scheme]. */
    fun backgroundAttributes(scheme: EditorColorsScheme, key: TextAttributesKey): TextAttributes? =
      if (key == PatchHighlighterColors.CONTEXT_LINE) PatchHighlighterColors.contextLineAttributes(scheme) else scheme.getAttributes(key)

    private fun attributesOf(scheme: EditorColorsScheme, keys: Array<TextAttributesKey>): TextAttributes = when {
      keys.isEmpty() -> TextAttributes()
      keys.size == 1 && keys[0] == PatchHighlighterColors.CONTEXT_LINE -> PatchHighlighterColors.contextLineAttributes(scheme)
      else -> LayeredTextAttributes.create(scheme, keys)
    }
  }
}
