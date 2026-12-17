package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.session.impl.dto.Osc8HyperlinkDto
import org.jetbrains.plugins.terminal.session.impl.dto.StyleRangeDto

/** The real region and cursor used for prediction matching. The controller owns and updates this state. */
internal data class TerminalTypeAheadRealState(
  val region: TerminalTypeAheadRegion,
  /** The text within [region], without the trailing line separator. */
  val text: String,
  /** Style and hyperlink offsets are relative to the start of [region]. */
  val styles: List<StyleRangeDto>,
  val hyperlinks: List<Osc8HyperlinkDto>,
  /** The real cursor can be outside [region], including on a later line. */
  val cursorPosition: TerminalLogicalPosition,
  /** Whether the tracked logical line has a separator after it. */
  val hasLineBreak: Boolean,
  /** False when a real update removes the tracked line. */
  val isLinePresent: Boolean,
)
