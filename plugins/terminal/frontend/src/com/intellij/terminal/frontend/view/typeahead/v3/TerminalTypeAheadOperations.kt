package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

internal object TerminalTypeAheadOperations {
  /**
   * Inserts [text] at the cursor. The hard right border is exclusive and applies only to the alternate buffer.
   * A missing border leaves the line unbounded. A cursor transition ends the result with a newline.
   * The cursor moves to the start of the next line. Text after the transition is discarded.
   * The caller supplies a single-line state with a nonnegative start column.
   *
   * @return the resulting state, or null if the input or state is unsupported.
   */
  fun insert(
    state: TerminalTypeAheadPrediction,
    text: String,
    hardRightBorder: TerminalLogicalPosition,
    isAlternateBuffer: Boolean = false,
  ): TerminalTypeAheadPrediction? {
    if (text.isEmpty()) return state
    if (text.any { it.isISOControl() }) return null

    val startPosition = state.startPosition
    val cursorPosition = state.cursorPosition

    if (startPosition.lineIndex != cursorPosition.lineIndex ||
        cursorPosition.columnIndex < startPosition.columnIndex
      ) {
      return null
    }
    if (isAlternateBuffer &&
        cursorPosition.columnIndex >= hardRightBorder.columnIndex ||
        hardRightBorder.lineIndex != startPosition.lineIndex ||
        hardRightBorder.columnIndex <= startPosition.columnIndex
      ) {
      return null
    }

    val cursorOffset = cursorPosition.columnIndex - startPosition.columnIndex
    if (!state.text.isCodePointBoundary(cursorOffset)) return null

    val cursorColumn = cursorPosition.columnIndex.toLong() + text.length
    if (cursorColumn > Int.MAX_VALUE) return null

    val resultText = state.text.substring(0, cursorOffset) + text + state.text.substring(cursorOffset)
    if (!isAlternateBuffer) {
      return state.copy(
        text = resultText,
        cursorPosition = cursorPosition.copy(columnIndex = cursorColumn.toInt()),
      )
    }

    val lineLength = hardRightBorder.columnIndex - startPosition.columnIndex
    val firstLineText = resultText.truncateLine(lineLength)
    if (cursorColumn < hardRightBorder.columnIndex) {
      return state.copy(
        text = firstLineText,
        cursorPosition = cursorPosition.copy(columnIndex = cursorColumn.toInt()),
      )
    }

    return state.copy(
      text = firstLineText + '\n',
      cursorPosition = TerminalLogicalPosition(startPosition.lineIndex + 1, 0),
    )
  }

  fun overwrite(
    state: TerminalTypeAheadPrediction,
    text: String,
    hardRightBorder: TerminalLogicalPosition? = null,
    isAlternateBuffer: Boolean = false,
  ): TerminalTypeAheadPrediction? {
    TODO()
  }

  fun backspace(
    state: TerminalTypeAheadPrediction,
    hardRightBorder: TerminalLogicalPosition? = null,
    isAlternateBuffer: Boolean = false,
  ): TerminalTypeAheadPrediction? {
    TODO()
  }

  fun delete(
    state: TerminalTypeAheadPrediction,
    hardRightBorder: TerminalLogicalPosition? = null,
    isAlternateBuffer: Boolean = false,
  ): TerminalTypeAheadPrediction? {
    TODO()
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
