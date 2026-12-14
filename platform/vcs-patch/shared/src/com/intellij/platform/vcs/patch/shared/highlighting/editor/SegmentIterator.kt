// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.Piece
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceIterator
import com.intellij.psi.tree.IElementType

/** Iterates over the pieces of a list of [Segment]s. */
internal class SegmentIterator(
  private val segments: List<Segment>,
  private var segmentIndex: Int,
  private var pieceIndex: Int,
  private val document: Document?,
  private val lineBackgrounds: Boolean,
) : HighlighterIterator {
  private val segment: Segment
    get() = segments[segmentIndex]

  private val piece: Piece
    get() = segment.pieces[pieceIndex]

  override fun getTextAttributes(): TextAttributes = piece.style.attributes(lineBackgrounds)

  override fun getTextAttributesKeys(): Array<TextAttributesKey> = piece.style.keys(lineBackgrounds)

  override fun getStart(): Int = segment.start + piece.start

  override fun getEnd(): Int = segment.start + piece.end

  override fun getTokenType(): IElementType? = piece.tokenType

  override fun advance() {
    if (segmentIndex >= segments.size) return
    if (segmentIndex < 0) segmentIndex = 0 else pieceIndex++
    skipForward()
  }

  override fun retreat() {
    if (segmentIndex < 0) return
    pieceIndex--
    while (segmentIndex >= 0 && pieceIndex < 0) {
      segmentIndex--
      pieceIndex = if (segmentIndex >= 0) segments[segmentIndex].pieces.size - 1 else 0
    }
  }

  override fun atEnd(): Boolean = segmentIndex < 0 || segmentIndex >= segments.size

  override fun getDocument(): Document? = document

  private fun skipForward() {
    while (segmentIndex < segments.size && pieceIndex >= segments[segmentIndex].pieces.size) {
      segmentIndex++
      pieceIndex = 0
    }
  }

  companion object {
    fun at(segments: List<Segment>, offset: Int, document: Document?, lineBackgrounds: Boolean): SegmentIterator {
      val segmentIndex = Segment.indexAt(segments, offset)
      val pieceIndex = segments.getOrNull(segmentIndex)?.let { PieceIterator.pieceIndexAt(it.pieces, offset - it.start) } ?: 0
      return SegmentIterator(segments, segmentIndex, pieceIndex, document, lineBackgrounds).also { it.skipForward() }
    }
  }
}
