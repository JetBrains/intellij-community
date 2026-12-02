package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

internal object TerminalTypeAheadOperations {
  fun insert(
    state: TerminalTypeAheadEditableState,
    text: String,
    hardEndPosition: TerminalLogicalPosition,
    isAlternateBuffer: Boolean,
  ): TerminalTypeAheadEditableState? {
    TODO()
  }

  fun overwrite(
    state: TerminalTypeAheadEditableState,
    text: String,
    hardEndPosition: TerminalLogicalPosition,
    isAlternateBuffer: Boolean,
  ): TerminalTypeAheadEditableState? {
    TODO()
  }

  fun backspace(
    state: TerminalTypeAheadEditableState,
    hardEndPosition: TerminalLogicalPosition,
    isAlternateBuffer: Boolean,
  ): TerminalTypeAheadEditableState? {
    TODO()
  }

  fun delete(
    state: TerminalTypeAheadEditableState,
    hardEndPosition: TerminalLogicalPosition,
    isAlternateBuffer: Boolean,
  ): TerminalTypeAheadEditableState? {
    TODO()
  }

}
