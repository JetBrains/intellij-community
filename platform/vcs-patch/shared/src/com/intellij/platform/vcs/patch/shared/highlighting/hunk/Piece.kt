// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.util.LayeredTextAttributes
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus
import java.util.Collections
import java.util.IdentityHashMap

/**
 * A contiguous range of the text with one token type and one [style].
 * [attributes] and [keys] are the variant with the line background.
 */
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
 * The attributes and the keys of a [Piece] in two variants: with the line background and without it.
 * A piece outside a hunk line has two equal variants.
 * [remap] computes the attributes again from the keys, so a change of the color scheme needs no lex.
 * With [backgroundUnder], the first key of [keys] is a line background under the attributes of the other keys.
 */
@ApiStatus.Internal
class PieceStyle(
  attributes: TextAttributes,
  val keys: Array<TextAttributesKey>,
  plainAttributes: TextAttributes,
  val plainKeys: Array<TextAttributesKey>,
  private val backgroundUnder: Boolean = false,
) {
  constructor(attributes: TextAttributes, keys: Array<TextAttributesKey>) : this(attributes, keys, attributes, keys)

  @Volatile
  var attributes: TextAttributes = attributes
    private set

  @Volatile
  var plainAttributes: TextAttributes = plainAttributes
    private set

  fun attributes(lineBackgrounds: Boolean): TextAttributes = if (lineBackgrounds) attributes else plainAttributes

  fun keys(lineBackgrounds: Boolean): Array<TextAttributesKey> = if (lineBackgrounds) keys else plainKeys

  /**
   * Sets the attributes of both variants from their keys in [scheme].
   * A language highlighter derives the attributes of a token from its keys, so the result is equal to a new lex.
   */
  internal fun remap(scheme: EditorColorsScheme) {
    plainAttributes = attributesOf(scheme, plainKeys)
    attributes = when {
      plainKeys === keys -> plainAttributes
      backgroundUnder -> TextAttributes.merge(backgroundAttributes(scheme, keys[0]), attributesOf(scheme, plainKeys))
      else -> attributesOf(scheme, keys)
    }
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

/**
 * Remaps the style of each of [pieces] to [scheme], once for each style, see [PieceStyle.remap].
 * A highlighter calls it for a new scheme in place of a new lex.
 */
internal fun remapStyles(pieces: Sequence<Piece>, scheme: EditorColorsScheme) {
  val styles = Collections.newSetFromMap(IdentityHashMap<PieceStyle, Boolean>())
  for (piece in pieces) {
    if (styles.add(piece.style)) piece.style.remap(scheme)
  }
}
