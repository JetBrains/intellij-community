package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.view.TerminalOutputModel

internal class AlternateBufferTypeAheadHandler : TerminalTypeAheadBufferHandler {
  override fun initializeRegion(
    text: String,
    cursorPosition: TerminalLogicalPosition,
    terminalWidth: Int,
  ): TerminalTypeAheadRegion {
    TODO("Initialize the alternate buffer boundaries from the real line state")
  }

  override fun onRealStateUpdated(state: TerminalTypeAheadRealState) {
    TODO("Handle the updated real state for the alternate buffer")
  }

  override fun predictTyping(state: TerminalTypeAheadPrediction, text: String): TerminalTypeAheadPrediction? {
    TODO("Predict typing within the alternate buffer boundaries")
  }

  override fun predictEnter(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction? {
    TODO("Handle Enter according to the alternate buffer rules")
  }

  override fun predictBackspace(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction? {
    TODO("Predict Backspace within the alternate buffer boundaries")
  }

  override fun prepareModelUpdate(
    prediction: TerminalTypeAheadPrediction,
    model: TerminalOutputModel,
  ): TerminalTypeAheadModelUpdate {
    TODO("Prepare the alternate buffer replacement, styles, and cursor position")
  }
}
