// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.tree.IElementType

/**
 * Collects a sorted list of [Piece]s.
 * It drops an empty range.
 * It merges a piece into the last one when the ranges meet and the token type, the attributes and the keys are equal.
 */
internal class PieceListBuilder {
  val pieces: ArrayList<Piece> = ArrayList()

  private val plainAttributes = TextAttributes()

  /** Adds a piece without keys. */
  fun addPlain(start: Int, end: Int, tokenType: IElementType?) {
    add(start, end, tokenType, plainAttributes, TextAttributesKey.EMPTY_ARRAY)
  }

  fun add(start: Int, end: Int, tokenType: IElementType?, attributes: TextAttributes, keys: Array<TextAttributesKey>) {
    if (start >= end) return
    val last = pieces.lastOrNull()
    if (last != null && last.end == start && last.tokenType == tokenType && last.attributes == attributes && last.keys.contentEquals(keys)) {
      pieces[pieces.size - 1] = Piece(last.start, end, last.tokenType, last.attributes, last.keys)
    }
    else {
      pieces += Piece(start, end, tokenType, attributes, keys)
    }
  }
}
