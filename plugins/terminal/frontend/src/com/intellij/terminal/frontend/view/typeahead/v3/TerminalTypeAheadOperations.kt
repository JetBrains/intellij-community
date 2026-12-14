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
   * The cursor moves to the start of the next line. Text after the transition is discarded.
   * The caller supplies a single-line state with a nonnegative start column.
   *
   * @return the resulting state, or null if the input or state is unsupported.
   */
  private fun insert(text: String): TerminalTypeAheadPrediction? {
    if (text.isEmpty()) return state
    if (text.any { it.isISOControl() }) return null

    val rightBorder = if (isAlternateBuffer) hardRightBorder else null

    val newCursorPosition = cursorPosition.columnIndex.toLong() + text.length
    if (newCursorPosition > Int.MAX_VALUE) return null

    val lineText = state.text.padEnd(cursorOffset)
    val resultText = lineText.substring(0, cursorOffset) + text + lineText.substring(cursorOffset)
    if (!isAlternateBuffer) {
      return state.copy(
        text = resultText,
        cursorPosition = cursorPosition.copy(columnIndex = newCursorPosition.toInt()),
      )
    }

    val lineLength = rightBorder!!.columnIndex - startPosition.columnIndex
    val newLineText = resultText.truncateLine(lineLength)
    if (newCursorPosition < rightBorder.columnIndex) {
      return state.copy(
        text = newLineText,
        cursorPosition = cursorPosition.copy(columnIndex = newCursorPosition.toInt()),
      )
    }

    return state.copy(
      text = newLineText + '\n',
      cursorPosition = TerminalLogicalPosition(startPosition.lineIndex + 1, 0),
    )
  }

  private fun overwrite(text: String): TerminalTypeAheadPrediction? {
    TODO()
  }

  private fun backspace(): TerminalTypeAheadPrediction? {
    TODO()
  }

  private fun delete(): TerminalTypeAheadPrediction? {
    TODO()
  }

  private fun canPredict(): Boolean {
    if (startPosition.lineIndex != cursorPosition.lineIndex ||
        cursorPosition.columnIndex < startPosition.columnIndex) {
      return false
    }
    if (isAlternateBuffer) {
      val border = hardRightBorder ?: return false
      if (border.lineIndex != startPosition.lineIndex ||
          border.columnIndex <= startPosition.columnIndex ||
          cursorPosition.columnIndex >= border.columnIndex) {
        return false
      }
    }
    if (cursorOffset in 1 until state.text.length && !state.text.isCodePointBoundary(cursorOffset)) return false
    return true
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