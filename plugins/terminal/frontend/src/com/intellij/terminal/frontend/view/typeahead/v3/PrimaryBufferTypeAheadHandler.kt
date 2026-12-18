package com.intellij.terminal.frontend.view.typeahead.v3

// @spec community/plugins/terminal/openspec/specs/typeahead/spec.md

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.view.TerminalOutputModel

internal class PrimaryBufferTypeAheadHandler : TerminalTypeAheadBufferHandler {
  private var realState: TerminalTypeAheadRealState? = null
  private var realEditableTextEndOffset: Int? = null
  private var editableTextEndOffset: Int? = null

  override fun initializeRegion(
    text: String,
    cursorPosition: TerminalLogicalPosition,
  ): TerminalTypeAheadRegion {
    val region = TerminalTypeAheadRegion(cursorPosition.copy(columnIndex = 0), null)
    val state = realState
    if (state == null || !state.isLinePresent || state.region != region ||
        state.cursorPosition != cursorPosition || state.text != text.padEnd(cursorPosition.columnIndex)) {
      realEditableTextEndOffset = cursorPosition.columnIndex
    }
    editableTextEndOffset = realEditableTextEndOffset
    realState = null
    LOG.debug { "Initialized the primary region: region=$region, editableEnd=$editableTextEndOffset" }
    return region
  }

  override fun onRealStateUpdated(state: TerminalTypeAheadRealState) {
    val previousState = realState
    realState = state
    if (!state.isLinePresent || state.cursorPosition.lineIndex != state.region.startPosition.lineIndex) {
      realEditableTextEndOffset = null
      LOG.debug { "Cleared the real editable end: region=${state.region}, cursor=${state.cursorPosition}" }
      return
    }

    val cursorOffset = state.cursorPosition.columnIndex - state.region.startPosition.columnIndex
    if (previousState == null || !previousState.isLinePresent || previousState.region != state.region ||
        previousState.cursorPosition.lineIndex != state.region.startPosition.lineIndex) {
      realEditableTextEndOffset = maxOf(realEditableTextEndOffset ?: 0, cursorOffset)
      return
    }

    val previousCursorOffset = previousState.cursorPosition.columnIndex - previousState.region.startPosition.columnIndex
    val previousEndOffset = realEditableTextEndOffset ?: previousCursorOffset
    val text = state.text.trimTrailingSpacesAfterCursor(cursorOffset)
    val previousText = previousState.text.trimTrailingSpacesAfterCursor(previousCursorOffset)
    val textDelta = text.length - previousText.length
    val change = if (textDelta >= 0) {
      minOf(textDelta, (cursorOffset - previousCursorOffset).coerceAtLeast(0))
    }
    else {
      var changeStart = 0
      while (changeStart < text.length && text[changeStart] == previousText[changeStart]) changeStart++
      if (cursorOffset < previousCursorOffset) changeStart = minOf(changeStart, cursorOffset)
      -minOf(-textDelta, (previousEndOffset - changeStart).coerceAtLeast(0))
    }
    realEditableTextEndOffset = maxOf(cursorOffset, minOf(text.length, previousEndOffset + change))
    LOG.debug {
      "Updated the real editable end: offset=$previousEndOffset->$realEditableTextEndOffset, " +
      "textDelta=$textDelta, cursorOffset=$previousCursorOffset->$cursorOffset"
    }
  }

  override fun predictTyping(state: TerminalTypeAheadPrediction, text: String): TerminalTypeAheadPrediction? {
    val cursorOffset = state.cursorPosition.columnIndex - state.startPosition.columnIndex
    val operation = if (cursorOffset >= (editableTextEndOffset ?: cursorOffset) || cursorOffset >= state.text.length) {
      TerminalTypeAheadOperation.Overwrite(text)
    }
    else {
      TerminalTypeAheadOperation.Insert(text)
    }
    return predict(state, operation)
  }

  override fun predictEnter(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction {
    editableTextEndOffset = null
    return state.copy(text = state.text + '\n')
  }

  override fun predictBackspace(state: TerminalTypeAheadPrediction): TerminalTypeAheadPrediction? {
    return predict(state, TerminalTypeAheadOperation.Backspace)
  }

  private fun predict(state: TerminalTypeAheadPrediction, operation: TerminalTypeAheadOperation): TerminalTypeAheadPrediction? {
    val prediction = TerminalTypeAheadOperations(state).predict(operation) ?: return null
    val cursorOffset = state.cursorPosition.columnIndex - state.startPosition.columnIndex
    val endOffset = editableTextEndOffset ?: cursorOffset
    val newCursorOffset = prediction.cursorPosition.columnIndex - prediction.startPosition.columnIndex
    val change = when (operation) {
      is TerminalTypeAheadOperation.Insert -> operation.text.length
      is TerminalTypeAheadOperation.Overwrite -> 0
      TerminalTypeAheadOperation.Backspace -> newCursorOffset - cursorOffset
      TerminalTypeAheadOperation.Delete -> -minOf(state.text.length - prediction.text.length, (endOffset - cursorOffset).coerceAtLeast(0))
    }
    editableTextEndOffset = maxOf(newCursorOffset, endOffset + change)
    LOG.debug {
      "Predicted primary edit: operation=${operation.javaClass.simpleName}, " +
      "start=${state.startPosition}, cursor=${prediction.cursorPosition}, editableEnd=$endOffset->$editableTextEndOffset"
    }
    return prediction
  }

  override fun prepareModelUpdate(
    prediction: TerminalTypeAheadPrediction,
    model: TerminalOutputModel,
  ): TerminalTypeAheadModelUpdate {
    return prepareTypeAheadModelUpdate(prediction, model, rightBorder = null)
  }

  companion object {
    private val LOG = logger<PrimaryBufferTypeAheadHandler>()
  }
}
