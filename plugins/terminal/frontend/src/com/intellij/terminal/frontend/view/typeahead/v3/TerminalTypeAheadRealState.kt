package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

/** The real region and cursor used for prediction matching. The controller owns and updates this state. */
internal data class TerminalTypeAheadRealState(
  val region: TerminalTypeAheadRegion,
  /** The text within [region], without the trailing line separator. */
  val text: String,
  /** The real cursor can be outside [region], including on a later line. */
  val cursorPosition: TerminalLogicalPosition,
  /** Whether the tracked logical line has a separator after it. */
  val hasLineBreak: Boolean,
  /** False when a real update removes the tracked line. */
  val isLinePresent: Boolean,
)
