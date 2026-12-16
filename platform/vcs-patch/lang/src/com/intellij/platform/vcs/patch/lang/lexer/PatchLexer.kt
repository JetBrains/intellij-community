// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.lexer.LexerBase
import com.intellij.openapi.diff.impl.patch.PatchFormatConstants
import com.intellij.openapi.util.text.StringUtil.isLineBreak
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchHunkHeader
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

internal const val HUNK_CAN_START = 0

/** The state in a unified hunk without the counts of a full header. */
internal const val IN_UNIFIED_HUNK = 1
internal const val IN_CONTEXT_HUNK = 2
internal const val OUTSIDE_HUNK = 3

/** The flag of a state in a unified hunk that follows the counts of its header. See [PatchLexer]. */
private const val COUNTED = 1 shl 30

/** The flag of a counted state at the start of a line. Without it, a line break ends the line before it. */
private const val AT_LINE_START = 1 shl 29

/** The flag of a counted state after the first line of the hunk. Without it, a no-newline marker ends the hunk. */
private const val LINE_READ = 1 shl 28

private const val COUNT_BITS = 14

/** The largest count that a counted state holds. A header with a larger count opens a hunk without counts. */
internal const val MAX_HUNK_COUNT: Int = (1 shl COUNT_BITS) - 1

@ApiStatus.Internal
const val CONTEXT_HUNK_SEPARATOR = "***************"

private val CONTEXT_BEFORE_RANGE = Regex("""\*\*\* \d+(,\d+)? \*\*\*\*.*""")
private val CONTEXT_AFTER_RANGE = Regex("""--- \d+(,\d+)? ----.*""")

/**
 * Splits a patch into one token per line. A sequence of line breaks is one [TokenType.WHITE_SPACE] token,
 * except in a counted hunk.
 * An `Index: ` line outside a hunk is a [PatchTokenTypes.INDEX_LINE].
 *
 * The state tells whether the line is in a unified hunk, in a context hunk, or outside a hunk.
 * A hunk ends at a line that cannot be a hunk line, as in [com.intellij.openapi.diff.impl.patch.PatchReader].
 *
 * A unified hunk with a full `@@ -a,b +c,d @@` header is a counted hunk. It follows the counts of the header, as
 * `PatchReader` does:
 * - While a count is left, a line that starts with `+`, `-` or a space is a hunk line, also `--- x` and `-- `.
 *   A context line takes one line of each count, a removed line one line of the before count, and an added line one
 *   line of the after count.
 * - While a count is left, an empty line is a [PatchTokenTypes.CONTEXT_LINE]. Its token is its line break.
 * - A `\ No newline at end of file` line takes no count. Only this line can follow the last counted line.
 *   As the first line of the hunk, it ends the hunk, because `PatchReader` accepts it only after a line.
 *   In each hunk, only a line with this start is a [PatchTokenTypes.NO_NEWLINE_MARKER], as in `PatchReader`.
 * - Another line, or an empty line after the last counted line, ends the hunk.
 * The state of a counted hunk holds the counts that are left. A count above [MAX_HUNK_COUNT] gives a hunk without counts.
 *
 * A hunk without counts ends only at a line that cannot be a hunk line. An empty line does not end it.
 * The line `-- ` also ends it: it is the signature line of a `git format-patch` mail.
 * A `--- ` line ends it too, because it can be the file header of the next file.
 *
 * A bare `@@` line is a [PatchTokenTypes.HUNK_HEADER] and opens a unified hunk without counts, as in the `apply_patch` format.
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
      if (isCounted(state) && lexCountedLineBreak()) return
      while (end < bufferEnd && isLineBreak(chars[end])) end++
      tokenEnd = end
      tokenType = TokenType.WHITE_SPACE
      return
    }

    while (end < bufferEnd && !isLineBreak(chars[end])) end++
    tokenEnd = end
    lexLine()
  }

  /**
   * Lexes the line break at the token start in a counted hunk. Returns false when the hunk ends there.
   * Then the line breaks from the token start are one [TokenType.WHITE_SPACE] token outside the hunk.
   * After the last counted line, the line break of the line and the empty lines after it are one token too.
   * Only one line break keeps the hunk open, because a no-newline marker can follow it.
   */
  private fun lexCountedLineBreak(): Boolean {
    val breakEnd = if (chars[tokenStart] == '\r' && tokenStart + 1 < bufferEnd && chars[tokenStart + 1] == '\n') tokenStart + 2 else tokenStart + 1
    tokenEnd = breakEnd
    if (state and AT_LINE_START == 0) {
      tokenType = TokenType.WHITE_SPACE
      stateAfterToken = state or AT_LINE_START
      if (countsLeft(state)) return true
      while (tokenEnd < bufferEnd && isLineBreak(chars[tokenEnd])) tokenEnd++
      if (tokenEnd > breakEnd) stateAfterToken = OUTSIDE_HUNK
      return true
    }
    if (countsLeft(state)) {
      tokenType = PatchTokenTypes.CONTEXT_LINE
      stateAfterToken = countedState(beforeLeft(state) - 1, afterLeft(state) - 1, atLineStart = true)
      return true
    }
    stateAfterToken = OUTSIDE_HUNK
    return false
  }

  private fun lexLine() {
    when {
      isCounted(state) -> if (lexCountedHunkLine()) return
      state == IN_UNIFIED_HUNK -> if (lexUnifiedHunkLine()) return
      state == IN_CONTEXT_HUNK -> if (lexContextHunkLine()) return
      state == HUNK_CAN_START -> if (!startsWith("+++ ") && lexUnifiedHunkLine()) return
    }
    lexOutsideHunkLine()
  }

  private fun lexUnifiedHunkLine(): Boolean {
    if (startsWith("--- ") || startsWith("diff ") || isSignatureLine()) return false
    if (isUnifiedHunkStart()) {
      tokenType = PatchTokenTypes.HUNK_HEADER
      stateAfterToken = stateAfterHunkHeader()
      return true
    }
    tokenType = when {
      isNoNewlineMarker() -> PatchTokenTypes.NO_NEWLINE_MARKER
      else -> when (chars[tokenStart]) {
        '+' -> PatchTokenTypes.ADDED_LINE
        '-' -> PatchTokenTypes.REMOVED_LINE
        ' ' -> PatchTokenTypes.CONTEXT_LINE
        else -> return false
      }
    }
    stateAfterToken = IN_UNIFIED_HUNK
    return true
  }

  /** Lexes a line of a counted hunk by the rules of [PatchLexer]. Returns false when the line ends the hunk. */
  private fun lexCountedHunkLine(): Boolean {
    val before = beforeLeft(state)
    val after = afterLeft(state)
    if (isNoNewlineMarker()) {
      if (state and LINE_READ == 0) return false
      tokenType = PatchTokenTypes.NO_NEWLINE_MARKER
      stateAfterToken = countedState(before, after, atLineStart = false)
      return true
    }
    if (!countsLeft(state)) return false
    when (chars[tokenStart]) {
      '+' -> {
        tokenType = PatchTokenTypes.ADDED_LINE
        stateAfterToken = countedState(before, after - 1, atLineStart = false)
      }
      '-' -> {
        tokenType = PatchTokenTypes.REMOVED_LINE
        stateAfterToken = countedState(before - 1, after, atLineStart = false)
      }
      ' ' -> {
        tokenType = PatchTokenTypes.CONTEXT_LINE
        stateAfterToken = countedState(before - 1, after - 1, atLineStart = false)
      }
      else -> return false
    }
    return true
  }

  /**
   * Returns the state after the unified hunk header of the current line. A full header with counts up to
   * [MAX_HUNK_COUNT] opens a counted hunk. Another header opens a hunk without counts.
   */
  private fun stateAfterHunkHeader(): Int {
    if (!startsWith("@@ ")) return IN_UNIFIED_HUNK
    val header = PatchHunkHeader.parse(line()) ?: return IN_UNIFIED_HUNK
    if (header.beforeCount > MAX_HUNK_COUNT || header.afterCount > MAX_HUNK_COUNT) return IN_UNIFIED_HUNK
    return countedState(header.beforeCount, header.afterCount, atLineStart = false, lineRead = false)
  }

  private fun lexContextHunkLine(): Boolean {
    tokenType = when {
      startsWith(CONTEXT_HUNK_SEPARATOR) -> PatchTokenTypes.HUNK_HEADER
      startsWith("*** ") && CONTEXT_BEFORE_RANGE.matches(line()) -> PatchTokenTypes.HUNK_HEADER
      startsWith("--- ") && CONTEXT_AFTER_RANGE.matches(line()) -> PatchTokenTypes.HUNK_HEADER
      startsWith("*** ") || startsWith("--- ") || startsWith("diff ") -> return false
      isNoNewlineMarker() -> PatchTokenTypes.NO_NEWLINE_MARKER
      else -> when (chars[tokenStart]) {
        '+' -> PatchTokenTypes.ADDED_LINE
        '-' -> PatchTokenTypes.REMOVED_LINE
        '!' -> PatchTokenTypes.CHANGED_LINE
        ' ' -> PatchTokenTypes.CONTEXT_LINE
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
        stateAfterToken = stateAfterHunkHeader()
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

  /** Returns true for a `\ No newline at end of file` line. `PatchReader` checks only this start, so the lexer does too. */
  private fun isNoNewlineMarker(): Boolean = startsWith(PatchFormatConstants.NO_NEWLINE_SIGNATURE)

  /** Returns true for the line `-- `, the signature line of a `git format-patch` mail. */
  private fun isSignatureLine(): Boolean = tokenEnd - tokenStart == SIGNATURE_LINE.length && startsWith(SIGNATURE_LINE)

  private fun line(): CharSequence = buffer.subSequence(tokenStart, tokenEnd)
}

private const val SIGNATURE_LINE = "-- "

/** Returns true when [state] is the state of a counted hunk. */
internal fun isCounted(state: Int): Boolean = state and COUNTED != 0

private fun beforeLeft(state: Int): Int = (state shr COUNT_BITS) and MAX_HUNK_COUNT

private fun afterLeft(state: Int): Int = state and MAX_HUNK_COUNT

private fun countsLeft(state: Int): Boolean = beforeLeft(state) > 0 || afterLeft(state) > 0

/**
 * Returns the counted state with [before] and [after] lines left. A negative count is 0, as `PatchReader` counts.
 * [lineRead] tells whether the hunk has a line.
 */
private fun countedState(before: Int, after: Int, atLineStart: Boolean, lineRead: Boolean = true): Int =
  COUNTED or (if (atLineStart) AT_LINE_START else 0) or (if (lineRead) LINE_READ else 0) or
  (maxOf(before, 0) shl COUNT_BITS) or maxOf(after, 0)

/** The token of one line and the lexer state after it, see [lineToken]. */
internal data class LineToken(val type: IElementType, val stateAfter: Int)

/**
 * Lexes [line] in the lexer [state]. Returns its token and the state after it, or null when [line] is not one token.
 * An empty line and a line with a line break are not one token.
 */
internal fun lineToken(line: CharSequence, state: Int): LineToken? {
  val lexer = PatchLexer()
  lexer.start(line, 0, line.length, state)
  val type = lexer.tokenType ?: return null
  if (lexer.tokenEnd != line.length) return null
  lexer.advance()
  return LineToken(type, lexer.state)
}

/** Lexes [line] in the lexer [state]. Returns the state after the line, or null when [line] is not one token of [type]. */
internal fun stateAfterLine(line: CharSequence, state: Int, type: IElementType): Int? =
  lineToken(line, state)?.takeIf { it.type == type }?.stateAfter

/** Returns true when the hunk header [line] opens a counted hunk, by the rules of [PatchLexer]. */
internal fun isCountedHunkHeader(line: CharSequence): Boolean =
  stateAfterLine(line, OUTSIDE_HUNK, PatchTokenTypes.HUNK_HEADER)?.let(::isCounted) == true

/** Returns the end of the line break at [index] of [text]: `\r\n` before [end] is one line break. */
@ApiStatus.Internal
fun lineBreakEnd(text: CharSequence, index: Int, end: Int): Int =
  if (text[index] == '\r' && index + 1 < end && text[index + 1] == '\n') index + 2 else index + 1
