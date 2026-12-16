package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAheadOutputModelController
import com.intellij.terminal.frontend.view.typeahead.findLineStartOffset
import com.intellij.terminal.frontend.view.typeahead.getCursorPosition
import com.intellij.terminal.frontend.view.typeahead.logicalPositionToOffset
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils.isReworkedTerminalEditor
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCursorPositionChangedEvent
import org.jetbrains.plugins.terminal.session.impl.dto.toDto
import org.jetbrains.plugins.terminal.view.TerminalLineIndex
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
import org.jetbrains.plugins.terminal.view.impl.updateContent
import kotlin.collections.lastOrNull

internal class TerminalTypeAheadOutputModelControllerV3(
  private val project: Project,
  private val outputModel: MutableTerminalOutputModel,
  private val coroutineScope: CoroutineScope,
  private val hardRightBorder: TerminalLogicalPosition? = null,
  private val enableInMonolith: Boolean = false,
  private val isAlternateBuffer: Boolean = false,
) : TerminalTypeAheadOutputModelController {
  override val model: MutableTerminalOutputModel = outputModel
  private val predictionQueue: ArrayDeque<TerminalTypeAheadPrediction> = ArrayDeque()
  private var realLineState: RealLineState? = null
  private var softRightBorder: TerminalLogicalPosition? = null
  private var lastConfirmedEpochId: Int = 0
  private var activeEpochId: Int = 1
  private var lastPredictionId: Int = 0
  private var lastShownPredictionId: Int = 0
  private var isPredictionSuspended: Boolean = false

  override fun type(string: String) {
    if (string.isEmpty() || isPredictionSuspended) return

    if (string == "\n") {
      handleEnter()
    }
    else {
      handleTyping(string)
    }
  }

  override fun backspace() {
    TODO("not implemented")
  }

  override fun updateContent(event: TerminalContentUpdatedEvent) {
    updateRealLineState(event)
    val prediction = if (realLineState?.isPredictionShown == true) {
      predictionQueue.first { it.id == lastShownPredictionId }
    }
    else {
      null
    }
    val displayEvent = if (prediction != null) preserveShownPrediction(event, prediction) else event
    updateOutputModel { outputModel.updateContent(displayEvent) }
  }

  override fun updateCursorPosition(event: TerminalCursorPositionChangedEvent) {
    realLineState = realLineState?.let { state ->
      state.copy(
        cursorPosition = TerminalLogicalPosition(event.logicalLineIndex, event.columnIndex),
        hasLineBreak = state.hasLineBreak || event.logicalLineIndex > state.startPosition.lineIndex,
        isLinePresent = state.isLinePresent || event.logicalLineIndex >= state.startPosition.lineIndex,
      )
    }
    if (realLineState?.isPredictionShown != true) {
      updateOutputModel { outputModel.updateCursorPosition(event.logicalLineIndex, event.columnIndex) }
    }
  }

  override fun applyPendingUpdates() {
    TODO("not implemented")
  }

  private fun updateRealLineState(event: TerminalContentUpdatedEvent) {
    val state = realLineState ?: return
    val cursorPosition = TerminalLogicalPosition(event.cursorLogicalLineIndex, event.cursorColumnIndex)
    val relativeLineIndex = state.startPosition.lineIndex - event.startLineLogicalIndex
    if (relativeLineIndex < 0) {
      realLineState = state.copy(cursorPosition = cursorPosition, hasLineBreak = true, isLinePresent = true)
      return
    }

    val lineStart = event.findLineStartOffset(relativeLineIndex)
    if (lineStart == null) {
      realLineState = state.copy(
        text = "",
        cursorPosition = cursorPosition,
        hasLineBreak = cursorPosition.lineIndex > state.startPosition.lineIndex,
        isLinePresent = cursorPosition.lineIndex >= state.startPosition.lineIndex,
      )
      return
    }
    val lineBreak = event.text.indexOf('\n', lineStart)
    val lineEnd = if (lineBreak == -1) event.text.length else lineBreak
    val startOffset = lineStart + minOf(state.startPosition.columnIndex, lineEnd - lineStart)
    val endOffset = if (isAlternateBuffer) {
      lineStart + minOf(hardRightBorder!!.columnIndex, lineEnd - lineStart)
    }
    else {
      lineEnd
    }
    realLineState = state.copy(
      text = event.text.substring(startOffset, endOffset),
      cursorPosition = cursorPosition,
      hasLineBreak = lineBreak != -1 || cursorPosition.lineIndex > state.startPosition.lineIndex,
      isLinePresent = true,
    )
  }

  private fun preserveShownPrediction(
    event: TerminalContentUpdatedEvent,
    prediction: TerminalTypeAheadPrediction,
  ): TerminalContentUpdatedEvent {
    val hasLineBreak = prediction.text.endsWith('\n')
    val cursorPosition = if (hasLineBreak) {
      TerminalLogicalPosition(prediction.startPosition.lineIndex + 1, 0)
    }
    else {
      prediction.cursorPosition
    }
    val displayEvent = event.copy(
      cursorLogicalLineIndex = cursorPosition.lineIndex,
      cursorColumnIndex = cursorPosition.columnIndex,
    )
    val relativeLineIndex = prediction.startPosition.lineIndex - event.startLineLogicalIndex
    if (relativeLineIndex < 0) return displayEvent

    val lineStart = event.findLineStartOffset(relativeLineIndex)
                    ?: TODO("Handle content updates without the line of a shown prediction.")
    val lineBreak = event.text.indexOf('\n', lineStart)
    val lineEnd = if (lineBreak == -1) event.text.length else lineBreak
    val replaceStart = lineStart + minOf(prediction.startPosition.columnIndex, lineEnd - lineStart)
    val replaceEnd = if (isAlternateBuffer) {
      lineStart + minOf(hardRightBorder!!.columnIndex, lineEnd - lineStart)
    }
    else if (hasLineBreak && lineBreak != -1) {
      lineEnd + 1
    }
    else {
      lineEnd
    }
    val padding = (prediction.startPosition.columnIndex - (lineEnd - lineStart)).coerceAtLeast(0)
    val replacementText = " ".repeat(padding) + prediction.text
    val shownStart = outputModel.logicalPositionToOffset(prediction.startPosition)
    val shownTextLength = prediction.text.length - if (hasLineBreak) 1 else 0
    val shownStyles = outputModel.getStylesInRange(shownStart, shownStart + shownTextLength.toLong()).map { style ->
      style.toDto().copy(
        startOffset = style.startOffset + padding,
        endOffset = style.endOffset + padding,
      )
    }
    return displayEvent.replaceText(replaceStart, replaceEnd, replacementText, shownStyles)
  }

  private fun handleTyping(string: String) {
    val state = getLastLogicalState()
    if (state == null) {
      recordPrediction(null)
      return
    }
    val boundary = if (isAlternateBuffer) hardRightBorder?.copy(lineIndex = state.startPosition.lineIndex) else null
    val operations = TerminalTypeAheadOperations(state, boundary, isAlternateBuffer)
    recordPrediction(operations.predict(TerminalTypeAheadOperation.Insert(string)))
  }

  private fun handleEnter() {
    if (isAlternateBuffer) {
      recordPrediction(null)
      return
    }

    val state = getLastLogicalState()
    if (state == null) {
      recordPrediction(null)
      return
    }

    recordPrediction(state.copy(text = state.text + '\n'))
  }

  private fun recordPrediction(prediction: TerminalTypeAheadPrediction?) {
    if (isPredictionSuspended) return
    if (prediction == null) {
      // TODO: Resume predictions after synchronization with the process output.
      isPredictionSuspended = true
      return
    }
    check(activeEpochId > 0)

    val lineBreakIndex = prediction.text.indexOf('\n')
    if (lineBreakIndex == -1) {
      appendPrediction(prediction)
    }
    else {
      require(lineBreakIndex == prediction.text.lastIndex)
      if (isAlternateBuffer) {
        appendPrediction(prediction.copy(
          text = prediction.text.dropLast(1),
        ))
      }
      else {
        appendPrediction(prediction)
      }
      activeEpochId++
      softRightBorder = null
      isPredictionSuspended = true
    }
    applyPredictions()
  }

  private fun appendPrediction(prediction: TerminalTypeAheadPrediction) {
    if (realLineState == null) {
      realLineState = captureRealLineState(prediction.startPosition)
    }
    predictionQueue.addLast(prediction.copy(
      id = ++lastPredictionId,
      epochId = activeEpochId,
      text = if (isAlternateBuffer) {
        prediction.text.padEnd(hardRightBorder!!.columnIndex - prediction.startPosition.columnIndex)
      }
      else {
        prediction.text
      },
    ))
  }

  private fun applyPredictions() {
    val prediction = predictionQueue.lastOrNull {
      it.epochId <= lastConfirmedEpochId && it.id > lastShownPredictionId
    } ?: return
    applyPredictionToModel(prediction, rightBorder = if (isAlternateBuffer) hardRightBorder!!.columnIndex else null)
    lastShownPredictionId = prediction.id
    realLineState?.isPredictionShown = true
  }

  private fun captureRealLineState(startPosition: TerminalLogicalPosition): RealLineState {
    val lineIndex = TerminalLineIndex.of(startPosition.lineIndex)
    val lineStart = outputModel.getStartOfLine(lineIndex)
    val lineEnd = outputModel.getEndOfLine(lineIndex)
    val startOffset = lineStart + startPosition.columnIndex.toLong()
    val endOffset = if (isAlternateBuffer) {
      (lineStart + hardRightBorder!!.columnIndex.toLong()).coerceAtMost(lineEnd)
    }
    else {
      lineEnd
    }
    return RealLineState(
      startPosition = startPosition,
      text = outputModel.getText(startOffset, endOffset).toString(),
      cursorPosition = outputModel.getCursorPosition(),
      hasLineBreak = lineIndex < outputModel.lastLineIndex,
    )
  }

  private fun applyPredictionToModel(prediction: TerminalTypeAheadPrediction, rightBorder: Int?) {
    outputModel.withTypeAhead {
      updateOutputModel {
        val lineIndex = TerminalLineIndex.of(prediction.startPosition.lineIndex)
        val lineStart = outputModel.getStartOfLine(lineIndex)
        val lineEnd = outputModel.getEndOfLine(lineIndex)
        val hasLineBreak = prediction.text.endsWith('\n')
        val replaceOffset = lineStart + prediction.startPosition.columnIndex.toLong()
        val replaceEndOffset = if (rightBorder != null) {
          (lineStart + rightBorder.toLong()).coerceAtMost(lineEnd)
        }
        else if (hasLineBreak && lineIndex < outputModel.lastLineIndex) {
          outputModel.getStartOfLine(lineIndex + 1)
        }
        else {
          lineEnd
        }

        val textLength = prediction.text.length - if (hasLineBreak) 1 else 0
        val styles = outputModel.getStylesInRange(replaceOffset, minOf(replaceEndOffset, lineEnd, replaceOffset + textLength.toLong()))
        outputModel.replaceContent(replaceOffset, (replaceEndOffset - replaceOffset).toInt(), prediction.text, styles)

        if (hasLineBreak) {
          val nextLineStart = outputModel.getStartOfLine(lineIndex + 1)
          outputModel.updateCursorPosition(nextLineStart)
        }
        else {
          outputModel.updateCursorPosition(outputModel.logicalPositionToOffset(prediction.cursorPosition))
        }
      }
    }
  }

  private fun updateOutputModel(update: Runnable) {
    val lookup = project.getServiceIfCreated(LookupManager::class.java)?.activeLookup
    if (lookup != null && lookup.topLevelEditor.isReworkedTerminalEditor) {
      lookup.performGuardedChange(update)
    }
    else {
      update.run()
    }
  }

  private fun getLastLogicalState(): TerminalTypeAheadPrediction? {
    val prediction = predictionQueue.lastOrNull()
    if (prediction != null && prediction.epochId == activeEpochId &&
        prediction.startPosition.lineIndex == prediction.cursorPosition.lineIndex) {
      return prediction
    }
    val cursorPosition = when {
      prediction == null -> outputModel.getCursorPosition()
      prediction.text.endsWith('\n') -> TerminalLogicalPosition(prediction.startPosition.lineIndex + 1, 0)
      else -> prediction.cursorPosition
    }
    return getModelState(cursorPosition)
  }

  private fun getModelState(cursorPosition: TerminalLogicalPosition): TerminalTypeAheadPrediction? {
    val lineIndex = TerminalLineIndex.of(cursorPosition.lineIndex)
    if (lineIndex < outputModel.firstLineIndex || lineIndex > outputModel.lastLineIndex) return null

    val boundary = if (isAlternateBuffer) hardRightBorder?.copy(lineIndex = cursorPosition.lineIndex) else null
    if (boundary != null) {
      require(cursorPosition.columnIndex <= boundary.columnIndex)
    }

    val lineStart = outputModel.getStartOfLine(lineIndex)
    val lineEnd = outputModel.getEndOfLine(lineIndex)
    val text = outputModel.getText(lineStart, lineEnd).toString()
    return TerminalTypeAheadPrediction(
      id = 0,
      epochId = activeEpochId,
      startPosition = TerminalLogicalPosition(cursorPosition.lineIndex, 0),
      text = if (boundary != null) text.take(boundary.columnIndex) else text,
      cursorPosition = cursorPosition,
    )
  }

  /** Stores the real text of the tracked area before predictions change the displayed model. */
  private data class RealLineState(
    val startPosition: TerminalLogicalPosition,
    val text: String,
    val cursorPosition: TerminalLogicalPosition,
    /** Whether the logical line has a separator after it in the real model. */
    val hasLineBreak: Boolean,
    /** False when a content update removes the tracked line. */
    val isLinePresent: Boolean = true,
    var isPredictionShown: Boolean = false,
  )

  companion object {
    private val LOG = logger<TerminalTypeAheadOutputModelControllerV3>()
  }
}
