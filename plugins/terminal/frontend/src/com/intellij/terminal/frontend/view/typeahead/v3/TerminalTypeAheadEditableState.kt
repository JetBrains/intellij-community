package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

internal data class TerminalTypeAheadEditableState (
    val startPosition: TerminalLogicalPosition,
    val text: String,
    val cursorPosition: TerminalLogicalPosition,
)