package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition

/** Describes the region tracked by the controller, independently of speculative boundary changes in the handler. */
internal data class TerminalTypeAheadRegion(
  val startPosition: TerminalLogicalPosition,
  /** The exclusive right column, or null to track through the end of the logical line. */
  val endColumn: Int?,
)
