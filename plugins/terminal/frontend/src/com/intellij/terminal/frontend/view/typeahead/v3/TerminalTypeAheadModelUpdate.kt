package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.session.impl.StyleRange
import org.jetbrains.plugins.terminal.view.TerminalOffset

/** A prepared text replacement and the cursor position after that replacement. */
internal data class TerminalTypeAheadModelUpdate(
  /** The start of the replaced range in the current model. */
  val offset: TerminalOffset,
  /** The number of UTF-16 code units to replace in the current model. */
  val length: Int,
  val text: String,
  /** Style offsets are relative to the start of [text]. */
  val styles: List<StyleRange>,
  val cursorPosition: TerminalLogicalPosition,
)
