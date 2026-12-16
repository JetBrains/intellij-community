package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

internal class TerminalTypeAheadOperations(
  private val state: TerminalTypeAheadPrediction,
  private val hardRightBorder: TerminalLogicalPosition? = null,
  private val isAlternateBuffer: Boolean = false,
) {
  private val startPosition = state.startPosition
  private val cursorPosition = state.cursorPosition
  private val cursorOffset = cursorPosition.columnIndex - startPosition.columnIndex

  fun predict(operation: TerminalTypeAheadOperation): TerminalTypeAheadPrediction? {
    if (!canPredict()) return null
    return when (operation) {
      is TerminalTypeAheadOperation.Insert -> insert(operation.text)
      is TerminalTypeAheadOperation.Overwrite -> overwrite(operation.text)
      TerminalTypeAheadOperation.Backspace -> backspace()
      TerminalTypeAheadOperation.Delete -> delete()
    }
  }

  /**
   * Inserts [text] at the cursor actual position. The primary buffer ignores the hard right border.
   * The alternate buffer requires a known, exclusive right border. A cursor transition ends the result with a newline.
   * The cursor stays at the end of the retained text before the newline. Text after the transition is discarded.
   * The caller supplies a single-line state with a nonnegative start column.
   *
   * @return the resulting state, or null if the input or state is unsupported.
   */
  private fun insert(text: String): TerminalTypeAheadPrediction? {
    if (text.isEmpty()) return state
    if (text.any { it.isISOControl() }) return null

    val newCursorColumn = cursorPosition.columnIndex.toLong() + text.length
    if (newCursorColumn > Int.MAX_VALUE) return null

    val lineText = state.text.padEnd(cursorOffset)
    val resultText = lineText.substring(0, cursorOffset) + text + lineText.substring(cursorOffset)

    return createPrediction(resultText, newCursorColumn)
  }

  private fun overwrite(text: String): TerminalTypeAheadPrediction? {
    if (text.isEmpty()) return state
    if (text.any { it.isISOControl() }) return null

    val newCursorColumn = cursorPosition.columnIndex.toLong() + text.length
    if (newCursorColumn > Int.MAX_VALUE) return null

    val lineText = state.text.padEnd(cursorOffset)
    val replacementEndOffset = cursorOffset + minOf(text.length, lineText.length - cursorOffset)
    val remainingText = lineText.substringAfterOverwrite(replacementEndOffset)
    val resultText = lineText.substring(0, cursorOffset) + text + remainingText

    return createPrediction(resultText, newCursorColumn)
  }

  private fun backspace(): TerminalTypeAheadPrediction? {
    if (cursorOffset == 0) return null

    val lineText = state.text.padEnd(cursorOffset)
    // Move back by one code point to avoid splitting a UTF-16 surrogate pair.
    val deletionStartOffset = Character.offsetByCodePoints(lineText, cursorOffset, -1)
    val newCursorColumn = startPosition.columnIndex + deletionStartOffset
    val resultText = lineText.removeRange(deletionStartOffset, cursorOffset)

    return createPrediction(resultText, newCursorColumn.toLong())
  }

  private fun delete(): TerminalTypeAheadPrediction? {
    if (cursorOffset >= state.text.length) return null

    // Move forward by one code point to avoid splitting a UTF-16 surrogate pair.
    val deletionEndOffset = Character.offsetByCodePoints(state.text, cursorOffset, 1)
    val resultText = state.text.removeRange(cursorOffset, deletionEndOffset)

    return createPrediction(resultText, cursorPosition.columnIndex.toLong())
  }

  private fun canPredict(): Boolean {
    if (startPosition.lineIndex != cursorPosition.lineIndex ||
        cursorPosition.columnIndex < startPosition.columnIndex) {
      return false
    }
    if (isAlternateBuffer) {
      if (hardRightBorder == null) return false
      if (hardRightBorder.lineIndex != startPosition.lineIndex ||
          hardRightBorder.columnIndex <= startPosition.columnIndex ||
          cursorPosition.columnIndex >= hardRightBorder.columnIndex) {
        return false
      }
    }
    if (cursorOffset in 1 until state.text.length && !state.text.isCodePointBoundary(cursorOffset)) return false
    return true
  }

  private fun createPrediction(text: String, cursorColumn: Long): TerminalTypeAheadPrediction {
    val lineText = if (isAlternateBuffer) {
      text.truncateLine(hardRightBorder!!.columnIndex - startPosition.columnIndex)
    }
    else {
      text
    }
    val isWrapped = isAlternateBuffer && cursorColumn >= hardRightBorder!!.columnIndex
    val newCursorPosition = if (isWrapped) {
      cursorPosition.copy(columnIndex = startPosition.columnIndex + lineText.length)
    }
    else {
      cursorPosition.copy(columnIndex = cursorColumn.toInt())
    }

    return state.copy(
      text = if (isWrapped) lineText + '\n' else lineText,
      cursorPosition = newCursorPosition,
    )
  }

  /** Keeps the remaining text and replaces a split surrogate at its start with a space. */
  private fun String.substringAfterOverwrite(offset: Int): String {
    return if (offset in 1 until length && !isCodePointBoundary(offset)) {
      " " + substring(offset + 1)
    }
    else {
      substring(offset)
    }
  }

  /** Truncates the line and replaces a split surrogate at its end with a space. */
  private fun String.truncateLine(maxLength: Int): String {
    return if (maxLength in 1 until length && !isCodePointBoundary(maxLength)) {
      substring(0, maxLength - 1) + ' '
    }
    else {
      take(maxLength)
    }
  }

  /**
   * Checks whether [offset] avoids splitting a character represented by a UTF-16 surrogate pair.
   * The caller supplies an offset strictly inside the string.
   */
  private fun String.isCodePointBoundary(offset: Int): Boolean {
    return !this[offset - 1].isHighSurrogate() || !this[offset].isLowSurrogate()
  }
}

internal sealed interface TerminalTypeAheadOperation {
  data class Insert(val text: String) : TerminalTypeAheadOperation

  data class Overwrite(val text: String) : TerminalTypeAheadOperation

  data object Backspace : TerminalTypeAheadOperation

  data object Delete : TerminalTypeAheadOperation
}
