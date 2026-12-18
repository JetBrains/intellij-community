package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.view.TerminalOutputModel

internal class AlternateBufferTypeAheadHandler(private val terminalWidth: () -> Int) : TerminalTypeAheadBufferHandler {
  private var hardRightBorder: TerminalLogicalPosition? = null

  override fun initializeRegion(
    text: String,
    cursorPosition: TerminalLogicalPosition,
  ): TerminalTypeAheadRegion {
    val width = terminalWidth()
    hardRightBorder = cursorPosition.copy(columnIndex = width)
    LOG.debug { "Initialized the alternate region: hardRightBorder=$hardRightBorder" }
    return TerminalTypeAheadRegion(cursorPosition.copy(columnIndex = 0), width)
  }

  override fun onRealStateUpdated(state: TerminalTypeAheadRealState) {
  }

  override fun predictTyping(state: TerminalTypeAheadPrediction, text: String): TerminalTypeAheadPrediction? {
    return predict(state, TerminalTypeAheadOperation.Insert(text))
  }

  override fun predictEnter(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction? {
    LOG.debug { "Cannot predict Enter in the alternate buffer" }
    return null
  }

  override fun predictBackspace(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction? {
    return predict(state, TerminalTypeAheadOperation.Backspace)
  }

  private fun predict(state: TerminalTypeAheadPrediction, operation: TerminalTypeAheadOperation): TerminalTypeAheadPrediction? {
    val prediction = TerminalTypeAheadOperations(state, hardRightBorder, isAlternateBuffer = true).predict(operation) ?: return null
    val width = hardRightBorder!!.columnIndex - state.startPosition.columnIndex
    val hasLineBreak = prediction.text.endsWith('\n')
    val text = prediction.text.removeSuffix("\n").padEnd(width)
    LOG.debug {
      "Predicted alternate edit: operation=${operation.javaClass.simpleName}, " +
      "start=${state.startPosition}, cursor=${prediction.cursorPosition}, hasLineBreak=$hasLineBreak"
    }
    return prediction.copy(text = if (hasLineBreak) text + '\n' else text)
  }

  override fun prepareModelUpdate(
    prediction: TerminalTypeAheadPrediction,
    model: TerminalOutputModel,
  ): TerminalTypeAheadModelUpdate {
    return prepareTypeAheadModelUpdate(prediction, model, rightBorder = requireNotNull(hardRightBorder).columnIndex)
  }

  companion object {
    private val LOG = logger<AlternateBufferTypeAheadHandler>()
  }
}
