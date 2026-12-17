package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.view.TerminalOutputModel

internal class PrimaryBufferTypeAheadHandler : TerminalTypeAheadBufferHandler {
  override fun initializeRegion(
    text: String,
    cursorPosition: TerminalLogicalPosition,
    terminalWidth: Int,
  ): TerminalTypeAheadRegion {
    TODO("Initialize the primary buffer boundaries from the real line state")
  }

  override fun onRealStateUpdated(state: TerminalTypeAheadRealState) {
    TODO("Update the primary buffer boundaries from the real state")
  }

  override fun predictTyping(state: TerminalTypeAheadPrediction, text: String): TerminalTypeAheadPrediction? {
    TODO("Select Insert or Overwrite for the primary buffer")
  }

  override fun predictEnter(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction? {
    TODO("Predict Enter in the primary buffer")
  }

  override fun predictBackspace(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction? {
    TODO("Predict Backspace in the primary buffer")
  }

  override fun prepareModelUpdate(
    prediction: TerminalTypeAheadPrediction,
    model: TerminalOutputModel,
  ): TerminalTypeAheadModelUpdate {
    TODO("Prepare the primary buffer replacement, styles, and cursor position")
  }
}
