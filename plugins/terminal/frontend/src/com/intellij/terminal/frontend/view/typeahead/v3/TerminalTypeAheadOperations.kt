package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

internal object TerminalTypeAheadOperations {
  fun insert(
    state: TerminalTypeAheadPrediction,
    text: String,
    hardRightBorder: TerminalLogicalPosition? = null,
    isAlternateBuffer: Boolean = false,
  ): TerminalTypeAheadPrediction? {
    TODO()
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
}
