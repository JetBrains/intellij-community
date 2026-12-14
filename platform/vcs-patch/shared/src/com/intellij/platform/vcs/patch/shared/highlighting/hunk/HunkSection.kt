// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diff.impl.patch.PatchLine
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType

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
