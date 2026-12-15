// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.util.LayeredTextAttributes
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus
import java.util.Collections
import java.util.IdentityHashMap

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
 */
@ApiStatus.Internal
class PieceStyle(attributes: TextAttributes, val keys: Array<TextAttributesKey>) {
  @Volatile
  var attributes: TextAttributes = attributes
    private set

  /**
   * Sets the attributes from the keys in [scheme].
   * A language highlighter derives the attributes of a token from its keys, so the result is equal to a new lex.
   */
  internal fun remap(scheme: EditorColorsScheme) {
    attributes = if (keys.isEmpty()) TextAttributes() else LayeredTextAttributes.create(scheme, keys)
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
