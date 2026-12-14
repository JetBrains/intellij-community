// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.syntax

import com.intellij.lexer.LexerBase
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.psi.tree.IElementType

/**
 * The flag of the state of a line part after the first part of its line.
 * [PatchLexer] uses the states 0 to 3, so a highlighter never restarts there.
 */
private const val NEXT_PART_STATE = 4

/**
 * The lexer of [PatchSyntaxHighlighter]. It gives the tokens of [PatchLexer],
 * but it splits a structure line into the parts of [structureLineParts].
 */
internal class PatchHighlightingLexer : LexerBase() {
  private val lexer = PatchLexer()
  private var tokenStart = 0
  private var tokenEnd = 0
  private var tokenType: IElementType? = null
  private var state = 0

  /** The parts of the current line, or null for a line of one part. */
  private var parts: List<LinePart>? = null
  private var partIndex = 0

  override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
    lexer.start(buffer, startOffset, endOffset, initialState and NEXT_PART_STATE.inv())
    takeLine()
  }

  override fun getState(): Int = state

  override fun getTokenType(): IElementType? = tokenType

  override fun getTokenStart(): Int = tokenStart

  override fun getTokenEnd(): Int = tokenEnd

  override fun getBufferSequence(): CharSequence = lexer.bufferSequence

  override fun getBufferEnd(): Int = lexer.bufferEnd

  override fun advance() {
    val parts = parts
    if (parts != null && partIndex + 1 < parts.size) {
      partIndex++
      takePart(parts[partIndex])
      state = lexer.state or NEXT_PART_STATE
      return
    }
    lexer.advance()
    takeLine()
  }

  private fun takeLine() {
    tokenStart = lexer.tokenStart
    tokenEnd = lexer.tokenEnd
    tokenType = lexer.tokenType
    state = lexer.state
    partIndex = 0
    val type = tokenType
    val parts = if (type == null) null else structureLineParts(type, lexer.bufferSequence, tokenStart, tokenEnd)
    this.parts = parts
    if (parts != null) takePart(parts[0])
  }

  private fun takePart(part: LinePart) {
    tokenStart = part.start
    tokenEnd = part.end
    tokenType = part.tokenType
  }
}
