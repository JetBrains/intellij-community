// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.tree.IElementType

/** Iterates over a list of [Piece]s, from the piece at [index]. */
internal class PieceIterator(private val pieces: List<Piece>, private var index: Int, private val document: Document?) :
  HighlighterIterator {
  override fun getTextAttributes(): TextAttributes = pieces[index].attributes

  override fun getTextAttributesKeys(): Array<TextAttributesKey> = pieces[index].keys

  override fun getStart(): Int = pieces[index].start

  override fun getEnd(): Int = pieces[index].end

  override fun getTokenType(): IElementType? = pieces[index].tokenType

  override fun advance() {
    if (index < pieces.size) index++
  }

  override fun retreat() {
    if (index > -1) index--
  }

  override fun atEnd(): Boolean = index < 0 || index >= pieces.size

  override fun getDocument(): Document? = document

  companion object {
    /** Returns the index of the last piece that starts at or before [offset], or 0. */
    fun pieceIndexAt(pieces: List<Piece>, offset: Int): Int {
      var low = 0
      var high = pieces.size - 1
      while (low < high) {
        val middle = (low + high + 1) ushr 1
        if (pieces[middle].start <= offset) low = middle else high = middle - 1
      }
      return low
    }
  }
}
