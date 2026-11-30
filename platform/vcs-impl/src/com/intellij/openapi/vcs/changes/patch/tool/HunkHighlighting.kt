// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diff.impl.patch.PatchLine
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType

/** A line of a hunk from [start] to [end], and its line break from [end] to [breakEnd]. */
internal class HunkLine(val kind: PatchLine.Type, val start: Int, val end: Int, val breakEnd: Int)

/** A contiguous range of the text with one token type and one set of attributes. */
internal class Piece(
  val start: Int,
  val end: Int,
  val tokenType: IElementType?,
  val attributes: TextAttributes,
  val keys: Array<TextAttributesKey>,
)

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

/**
 * A run of hunk lines that the language highlighter lexes together.
 *
 * A [unified] section has two sides. The before side holds the context and the removed lines.
 * The after side holds the context and the added lines.
 * A removed line takes its tokens from the before side. Every other line takes them from the after side.
 * A section that is not unified is one side.
 * The side text is the text of each line plus a line break.
 * The highlighter lexes each side text from offset 0, at the initial state of its lexer.
 * The part of a line without a token and the line break get a piece without keys.
 */
internal class HunkSection(private val text: CharSequence, private val lines: List<HunkLine>, private val unified: Boolean) {
  /**
   * Adds the pieces of the lines and of their line breaks to [builder] in order, so that they cover the lines without a gap.
   */
  fun addPieces(builder: PieceListBuilder, highlighter: EditorHighlighter) {
    val before = Side()
    val after = Side()
    fun sideOf(line: HunkLine): Side = if (unified && line.kind == PatchLine.Type.REMOVE) before else after
    val sideStarts = IntArray(lines.size)
    for ((index, line) in lines.withIndex()) {
      if (unified && line.kind == PatchLine.Type.CONTEXT) before.addText(line)
      sideStarts[index] = sideOf(line).add(line)
    }
    before.lex(highlighter)
    after.lex(highlighter)
    for ((index, line) in lines.withIndex()) {
      sideOf(line).addPieces(builder, line, sideStarts[index])
      builder.addPlain(line.end, line.breakEnd, TokenType.WHITE_SPACE)
    }
  }

  /** The text of one side of a hunk section, and the tokens of the language highlighter over it. */
  private inner class Side {
    private val sideText = StringBuilder()
    private val tokens = ArrayList<Token>()
    private var lineCount = 0
    private var cursor = 0

    /** Adds the line to the side and returns its start in the side text. */
    fun add(line: HunkLine): Int {
      lineCount++
      val start = sideText.length
      addText(line)
      return start
    }

    /** Adds the text of the line only. Such a line takes its tokens from the other side. */
    fun addText(line: HunkLine) {
      if (line.end > line.start) sideText.append(text, line.start, line.end)
      sideText.append('\n')
    }

    fun lex(highlighter: EditorHighlighter) {
      if (lineCount == 0) return
      try {
        highlighter.setText(sideText)
        val iterator = highlighter.createIterator(0)
        while (!iterator.atEnd()) {
          ProgressManager.checkCanceled()
          tokens += Token(iterator.start, iterator.end, iterator.tokenType, iterator.textAttributes ?: TextAttributes(),
                          iterator.textAttributesKeys)
          iterator.advance()
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.error(e)
        tokens.clear()
      }
    }

    fun addPieces(builder: PieceListBuilder, line: HunkLine, sideStart: Int) {
      val sideEnd = sideStart + (line.end - line.start)
      var offset = sideStart
      while (cursor < tokens.size && tokens[cursor].end <= sideStart) cursor++
      var index = cursor
      while (index < tokens.size && tokens[index].start < sideEnd) {
        val token = tokens[index]
        val tokenStart = maxOf(token.start, sideStart)
        val tokenEnd = minOf(token.end, sideEnd)
        if (tokenStart > offset) {
          builder.addPlain(line.start + offset - sideStart, line.start + tokenStart - sideStart, null)
        }
        builder.add(line.start + tokenStart - sideStart, line.start + tokenEnd - sideStart, token.tokenType, token.attributes, token.keys)
        offset = tokenEnd
        if (token.end > sideEnd) break
        index++
      }
      if (offset < sideEnd) {
        builder.addPlain(line.start + offset - sideStart, line.end, null)
      }
    }
  }

  private class Token(
    val start: Int,
    val end: Int,
    val tokenType: IElementType?,
    val attributes: TextAttributes,
    val keys: Array<TextAttributesKey>,
  )

  private companion object {
    private val LOG = logger<HunkSection>()
  }
}
