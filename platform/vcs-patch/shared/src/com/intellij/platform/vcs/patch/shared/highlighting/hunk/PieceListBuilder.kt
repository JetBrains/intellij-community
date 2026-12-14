// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.util.LayeredTextAttributes
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType

/**
 * Collects a sorted list of [Piece]s.
 * It drops an empty range.
 * It merges a piece into the last one when the ranges meet, the token types are equal and the styles are the same object.
 *
 * The builder interns the [PieceStyle]s of its pieces.
 * The pieces with equal keys share one style.
 * The token pieces with one background key and equal token attributes and keys share one style.
 * The builders from [newSection] share the tables of this builder.
 */
internal class PieceListBuilder private constructor(val scheme: EditorColorsScheme, private val tables: InternTables) {
  constructor(scheme: EditorColorsScheme) : this(scheme, InternTables())

  val pieces: ArrayList<Piece> = ArrayList()

  /** Returns an empty builder that shares the interned styles of this builder. */
  fun newSection(): PieceListBuilder = PieceListBuilder(scheme, tables)

  fun addGap(start: Int, end: Int) {
    add(Piece(start, end, TokenType.WHITE_SPACE, tables.gapStyle))
  }

  /** Adds a piece with the keys of [key] only in both variants, or with no key for a null [key]. */
  fun add(start: Int, end: Int, tokenType: IElementType?, key: TextAttributesKey?) {
    if (start >= end) return
    add(Piece(start, end, tokenType, keyStyle(key)))
  }

  fun add(start: Int, end: Int, tokenType: IElementType?, keys: Array<TextAttributesKey>) {
    if (start >= end) return
    add(Piece(start, end, tokenType, keysStyle(keys)))
  }

  /** Adds a piece of a hunk line without a language token. Only the variant with the background has [backgroundKey]. */
  fun addLine(start: Int, end: Int, tokenType: IElementType?, backgroundKey: TextAttributesKey?) {
    if (start >= end) return
    val style = tables.byBackground.getOrPut(backgroundKey) {
      val with = keyStyle(backgroundKey)
      val plain = keyStyle(null)
      PieceStyle(with.attributes, with.keys, plain.attributes, plain.keys)
    }
    add(Piece(start, end, tokenType, style))
  }

  /**
   * Adds a language token piece over a line with [backgroundKey].
   * In the variant with the background, the attributes are the attributes of [backgroundKey] under the token [attributes],
   * and the keys are packed the same way. The other variant has the token attributes and keys as they are.
   * A null [backgroundKey] gives two equal variants.
   */
  fun addToken(
    start: Int,
    end: Int,
    tokenType: IElementType?,
    backgroundKey: TextAttributesKey?,
    attributes: TextAttributes,
    keys: Array<TextAttributesKey>,
  ) {
    if (start >= end) return
    val style = tables.byToken.getOrPut(TokenStyle(backgroundKey, attributes, keys.asList())) {
      if (backgroundKey == null) PieceStyle(attributes, keys)
      else PieceStyle(TextAttributes.merge(PieceStyle.backgroundAttributes(scheme, backgroundKey), attributes),
                      SyntaxHighlighterBase.pack(backgroundKey, keys), attributes, keys, backgroundUnder = true)
    }
    add(Piece(start, end, tokenType, style))
  }

  private fun keyStyle(key: TextAttributesKey?): PieceStyle =
    tables.byKey.getOrPut(key) {
      val keys = SyntaxHighlighterBase.pack(key)
      if (key == PatchHighlighterColors.CONTEXT_LINE) PieceStyle(PatchHighlighterColors.contextLineAttributes(scheme), keys)
      else keysStyle(keys)
    }

  private fun keysStyle(keys: Array<TextAttributesKey>): PieceStyle =
    tables.byKeys.getOrPut(keys.asList()) { PieceStyle(LayeredTextAttributes.create(scheme, keys), keys) }

  private fun add(piece: Piece) {
    if (piece.start >= piece.end) return
    val last = pieces.lastOrNull()
    if (last != null && last.end == piece.start && last.tokenType == piece.tokenType && last.style === piece.style) {
      pieces[pieces.size - 1] = Piece(last.start, piece.end, last.tokenType, last.style)
    }
    else {
      pieces += piece
    }
  }

  /** The style of a language token over a background key. The token attributes compare by identity. */
  private class TokenStyle(val backgroundKey: TextAttributesKey?, val attributes: TextAttributes, val keys: List<TextAttributesKey>) {
    override fun equals(other: Any?): Boolean =
      other is TokenStyle && backgroundKey == other.backgroundKey && attributes === other.attributes && keys == other.keys

    override fun hashCode(): Int = (backgroundKey.hashCode() * 31 + System.identityHashCode(attributes)) * 31 + keys.hashCode()
  }

  private class InternTables {
    val gapStyle = PieceStyle(TextAttributes(), TextAttributesKey.EMPTY_ARRAY)
    val byKey = HashMap<TextAttributesKey?, PieceStyle>()
    val byKeys = HashMap<List<TextAttributesKey>, PieceStyle>()
    val byBackground = HashMap<TextAttributesKey?, PieceStyle>()
    val byToken = HashMap<TokenStyle, PieceStyle>()
  }
}
