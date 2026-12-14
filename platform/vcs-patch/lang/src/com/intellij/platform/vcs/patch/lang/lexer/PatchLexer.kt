// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.lexer.LexerBase
import com.intellij.openapi.util.text.StringUtil.isLineBreak
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

internal const val HUNK_CAN_START = 0
internal const val IN_UNIFIED_HUNK = 1
internal const val IN_CONTEXT_HUNK = 2
internal const val OUTSIDE_HUNK = 3

@ApiStatus.Internal
const val CONTEXT_HUNK_SEPARATOR = "***************"

private val CONTEXT_BEFORE_RANGE = Regex("""\*\*\* \d+(,\d+)? \*\*\*\*.*""")
private val CONTEXT_AFTER_RANGE = Regex("""--- \d+(,\d+)? ----.*""")

/**
 * Splits a patch into one token per line. A sequence of line breaks is one [TokenType.WHITE_SPACE] token.
 * An empty line does not end a hunk.
 * An `Index: ` line outside a hunk is a [PatchTokenTypes.INDEX_LINE].
 *
 * The state tells whether the line is in a unified hunk, in a context hunk, or outside a hunk.
 * A hunk ends at a line that cannot be a hunk line, as in [com.intellij.openapi.diff.impl.patch.PatchReader].
 * The line `-- ` also ends a unified hunk: it is the signature line of a `git format-patch` mail.
 * The lexer does not follow the line counts of a hunk header, so it stays tolerant of a hunk with wrong counts.
 * Thus a removed line `-- ` or `--- x` ends the hunk, but `PatchReader` reads it as a removed line while the counts allow it.
 *
 * A bare `@@` line is a [PatchTokenTypes.HUNK_HEADER] and opens a unified hunk, as in the `apply_patch` format.
 * At the text start and after a `+++ ` line, a hunk line opens a unified hunk without a header.
 * The state for this rule is the initial state 0, because each consumer starts the lexer with 0.
 * Thus the commit message after the first line of a `git format-patch` mail stays [PatchTokenTypes.TEXT].
 * A first line that starts with `-` becomes a [PatchTokenTypes.REMOVED_LINE].
 * [com.intellij.openapi.diff.impl.patch.PatchReader] skips a hunk without a full `@@ -a,b +c,d @@` header.
 *
 * The lexer reads the buffer through [CharWindow], and it checks a line at its offsets, without a sub-sequence.
 * The text of a document is an `ImmutableText` of many nodes, and a random access or a sub-sequence of it is slow.
 */
@ApiStatus.Internal
class PatchLexer : LexerBase() {
  private var buffer: CharSequence = ""
  private val chars = CharWindow()
  private var bufferEnd = 0
  private var tokenStart = 0
  private var tokenEnd = 0
  private var tokenType: IElementType? = null
  private var state = HUNK_CAN_START
  private var stateAfterToken = HUNK_CAN_START

  override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
    this.buffer = buffer
    chars.reset(buffer, endOffset)
    bufferEnd = endOffset
    tokenEnd = startOffset
    stateAfterToken = initialState
    advance()
  }

  override fun getState(): Int = state

  override fun getTokenType(): IElementType? = tokenType

  override fun getTokenStart(): Int = tokenStart

  override fun getTokenEnd(): Int = tokenEnd

  override fun getBufferSequence(): CharSequence = buffer

  override fun getBufferEnd(): Int = bufferEnd

  override fun advance() {
    tokenStart = tokenEnd
    state = stateAfterToken
    if (tokenStart >= bufferEnd) {
      tokenType = null
      return
    }

    var end = tokenStart
    if (isLineBreak(chars[end])) {
      while (end < bufferEnd && isLineBreak(chars[end])) end++
      tokenEnd = end
      tokenType = TokenType.WHITE_SPACE
      return
    }

    while (end < bufferEnd && !isLineBreak(chars[end])) end++
    tokenEnd = end
    lexLine()
  }

  private fun lexLine() {
    when (state) {
      IN_UNIFIED_HUNK -> if (lexUnifiedHunkLine()) return
      IN_CONTEXT_HUNK -> if (lexContextHunkLine()) return
      HUNK_CAN_START -> if (!startsWith("+++ ") && lexUnifiedHunkLine()) return
    }
    lexOutsideHunkLine()
  }

  private fun lexUnifiedHunkLine(): Boolean {
    if (startsWith("--- ") || startsWith("diff ") || isSignatureLine()) return false
    tokenType = when {
      isUnifiedHunkStart() -> PatchTokenTypes.HUNK_HEADER
      else -> when (chars[tokenStart]) {
        '+' -> PatchTokenTypes.ADDED_LINE
        '-' -> PatchTokenTypes.REMOVED_LINE
        ' ' -> PatchTokenTypes.CONTEXT_LINE
        '\\' -> PatchTokenTypes.NO_NEWLINE_MARKER
        else -> return false
      }
    }
    stateAfterToken = IN_UNIFIED_HUNK
    return true
  }

  private fun lexContextHunkLine(): Boolean {
    tokenType = when {
      startsWith(CONTEXT_HUNK_SEPARATOR) -> PatchTokenTypes.HUNK_HEADER
      startsWith("*** ") && CONTEXT_BEFORE_RANGE.matches(line()) -> PatchTokenTypes.HUNK_HEADER
      startsWith("--- ") && CONTEXT_AFTER_RANGE.matches(line()) -> PatchTokenTypes.HUNK_HEADER
      startsWith("*** ") || startsWith("--- ") || startsWith("diff ") -> return false
      else -> when (chars[tokenStart]) {
        '+' -> PatchTokenTypes.ADDED_LINE
        '-' -> PatchTokenTypes.REMOVED_LINE
        '!' -> PatchTokenTypes.CHANGED_LINE
        ' ' -> PatchTokenTypes.CONTEXT_LINE
        '\\' -> PatchTokenTypes.NO_NEWLINE_MARKER
        else -> return false
      }
    }
    stateAfterToken = IN_CONTEXT_HUNK
    return true
  }

  private fun lexOutsideHunkLine() {
    stateAfterToken = OUTSIDE_HUNK
    tokenType = when {
      isUnifiedHunkStart() -> {
        stateAfterToken = IN_UNIFIED_HUNK
        PatchTokenTypes.HUNK_HEADER
      }
      startsWith(CONTEXT_HUNK_SEPARATOR) -> {
        stateAfterToken = IN_CONTEXT_HUNK
        PatchTokenTypes.HUNK_HEADER
      }
      startsWith("diff ") -> PatchTokenTypes.COMMAND
      startsWith("+++ ") -> {
        stateAfterToken = HUNK_CAN_START
        PatchTokenTypes.FILE_HEADER
      }
      startsWith("--- ") || startsWith("*** ") -> PatchTokenTypes.FILE_HEADER
      startsWith("Index: ") -> PatchTokenTypes.INDEX_LINE
      else -> PatchTokenTypes.TEXT
    }
  }

  /** Returns true when the current line starts with [prefix]. */
  private fun startsWith(prefix: String): Boolean {
    if (tokenEnd - tokenStart < prefix.length) return false
    for (index in prefix.indices) {
      if (chars[tokenStart + index] != prefix[index]) return false
    }
    return true
  }

  /** Returns true for a `@@ ` line and for a bare `@@` line with blanks only after it. */
  private fun isUnifiedHunkStart(): Boolean {
    if (startsWith("@@ ")) return true
    if (!startsWith("@@")) return false
    return (tokenStart + 2 until tokenEnd).all { chars[it].isWhitespace() }
  }

  /** Returns true for the line `-- `, the signature line of a `git format-patch` mail. */
  private fun isSignatureLine(): Boolean = tokenEnd - tokenStart == SIGNATURE_LINE.length && startsWith(SIGNATURE_LINE)

  private fun line(): CharSequence = buffer.subSequence(tokenStart, tokenEnd)
}

private const val SIGNATURE_LINE = "-- "

/**
 * Lexes [line] in the lexer [state]. Returns the state after the line, or null when [line] is not one token of [type].
 * A line with a line break is more than one token.
 */
internal fun stateAfterLine(line: CharSequence, state: Int, type: IElementType): Int? {
  val lexer = PatchLexer()
  lexer.start(line, 0, line.length, state)
  if (lexer.tokenType != type || lexer.tokenEnd != line.length) return null
  lexer.advance()
  return lexer.state
}

/** Returns the end of the line break at [index] of [text]: `\r\n` before [end] is one line break. */
@ApiStatus.Internal
fun lineBreakEnd(text: CharSequence, index: Int, end: Int): Int =
  if (text[index] == '\r' && index + 1 < end && text[index + 1] == '\n') index + 2 else index + 1
