package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.view.TerminalOutputModel

/**
 * Predicts input and prepares display updates using the buffer rules and editing boundaries.
 * Each prediction method receives the latest logical state, including tentative predictions.
 * Prediction methods return null when the input cannot be predicted.
 */
internal interface TerminalTypeAheadBufferHandler {
  /**
   * Initializes the editing boundaries and returns the region for real state tracking.
   * The returned region excludes the soft boundary used to select editing operations.
   * [text] contains the complete logical line in primary, or the screen row in alternate, starting at column zero.
   * [cursorPosition] identifies that line and its cursor column. [terminalWidth] is the screen width in terminal columns.
   */
  fun initializeRegion(
    text: String,
    cursorPosition: TerminalLogicalPosition,
    terminalWidth: Int,
  ): TerminalTypeAheadRegion

  /** Receives the updated real state so the handler can adjust its internal boundaries. */
  fun onRealStateUpdated(state: TerminalTypeAheadRealState)

  /** Selects Insert or Overwrite using the current state and editing boundaries. */
  fun predictTyping(state: TerminalTypeAheadPrediction, text: String): TerminalTypeAheadPrediction?

  fun predictEnter(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction?

  fun predictBackspace(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction?

  /**
   * Prepares a replacement and cursor position without changing the model or the editing boundaries.
   * The controller prepares and applies the update on the EDT, with no model changes between these steps.
   */
  fun prepareModelUpdate(
    prediction: TerminalTypeAheadPrediction,
    model: TerminalOutputModel,
  ): TerminalTypeAheadModelUpdate
}
