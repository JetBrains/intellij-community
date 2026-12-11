package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

/** A text prediction with its cursor position and epoch identifier. */
internal data class TerminalTypeAheadPrediction(
  /** The controller assigns a positive ID when it queues the prediction. The initial state uses zero. */
  val id: Int,
  val epochId: Int,
  val startPosition: TerminalLogicalPosition,
  val text: String,
  val cursorPosition: TerminalLogicalPosition,
)
