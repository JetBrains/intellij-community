package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAheadOutputModelController
import com.intellij.terminal.frontend.view.typeahead.findLineStartOffset
import com.intellij.terminal.frontend.view.typeahead.getCursorPosition
import com.intellij.terminal.frontend.view.typeahead.logicalPositionToOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils.isReworkedTerminalEditor
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCursorPositionChangedEvent
import org.jetbrains.plugins.terminal.session.impl.dto.Osc8HyperlinkDto
import org.jetbrains.plugins.terminal.session.impl.dto.StyleRangeDto
import org.jetbrains.plugins.terminal.session.impl.dto.toDto
import org.jetbrains.plugins.terminal.view.TerminalLineIndex
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
import org.jetbrains.plugins.terminal.view.impl.updateContent
import kotlin.collections.lastOrNull
import kotlin.time.Duration.Companion.milliseconds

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
  /** The end of the predicted editable area, relative to its start position. */
  private var editableTextEndOffset: Int? = null
  private var lastConfirmedEpochId: Int = 0
  private var activeEpochId: Int = 1
  private var lastPredictionId: Int = 0
  private var lastShownPredictionId: Int = 0
  private var isPredictionSuspended: Boolean = false
  private var rollbackJob: Job? = null

  override fun type(string: String) {
    if (string.isEmpty() || isPredictionSuspended) return

    if (string == "\n") {
      handleEnter()
    }
    else {
      handleOperation(TerminalTypeAheadOperation.Insert(string))
    }
  }

  override fun backspace() {
    handleOperation(TerminalTypeAheadOperation.Backspace)
  }

  override fun updateContent(event: TerminalContentUpdatedEvent) {
    val previousState = getRealLineState()
    updateRealLineState(event)
    updateRealEditableTextEndOffset(previousState)
    val relativeLineIndex = previousState?.let { it.startPosition.lineIndex - event.startLineLogicalIndex }
    val isLineRemoved = relativeLineIndex != null && relativeLineIndex >= 0 && event.findLineStartOffset(relativeLineIndex) == null
    if (isLineRemoved || !confirmPredictions(previousState)) {
      if (previousState != null && event.startLineLogicalIndex > previousState.startPosition.lineIndex) {
        restoreRealLine()
      }
      resetPredictions()
      updateOutputModel { outputModel.updateContent(event) }
      return
    }

    val prediction = predictionQueue.lastOrNull { it.epochId <= lastConfirmedEpochId }
    if (prediction == null && previousState != null && event.startLineLogicalIndex > previousState.startPosition.lineIndex) {
      restoreRealLine()
    }
    val displayEvent = if (prediction != null) preserveShownPrediction(event, prediction) else event
    updateOutputModel { outputModel.updateContent(displayEvent) }
    lastShownPredictionId = prediction?.id ?: 0
    realLineState?.isPredictionShown = prediction != null
    if (predictionQueue.isEmpty()) editableTextEndOffset = realLineState?.editableTextEndOffset
    if (predictionQueue.isEmpty() && !isPredictionSuspended && activeEpochId > lastConfirmedEpochId) realLineState = null
    scheduleRollbackJob()
  }

  override fun updateCursorPosition(event: TerminalCursorPositionChangedEvent) {
    val previousState = getRealLineState()
    realLineState = realLineState?.withCursorPosition(TerminalLogicalPosition(event.logicalLineIndex, event.columnIndex))
    updateRealEditableTextEndOffset(previousState)
    if (!confirmPredictions(previousState)) {
      restoreRealLine()
      resetPredictions()
      updateOutputModel { outputModel.updateCursorPosition(event.logicalLineIndex, event.columnIndex) }
      return
    }
    if (predictionQueue.isEmpty()) {
      restoreRealLine()
      editableTextEndOffset = realLineState?.editableTextEndOffset
      lastShownPredictionId = 0
      realLineState?.isPredictionShown = false
      if (!isPredictionSuspended && activeEpochId > lastConfirmedEpochId) realLineState = null
    }
    applyPredictions()
    if (realLineState?.isPredictionShown != true) {
      updateOutputModel { outputModel.updateCursorPosition(event.logicalLineIndex, event.columnIndex) }
    }
    scheduleRollbackJob()
  }

  override fun applyPendingUpdates() {
    restoreRealLine()
    resetPredictions()
  }

  private fun confirmPredictions(previousState: RealLineState?): Boolean {
    val state = realLineState ?: return true
    if (!state.isLinePresent) return false
    if (isAlternateBuffer && state.cursorPosition.lineIndex != state.startPosition.lineIndex) return false

    val prediction = predictionQueue.firstOrNull {
      if (it.startPosition != state.startPosition) return@firstOrNull false
      val cursorMatches = if (it.text.endsWith('\n')) {
        state.hasLineBreak && state.cursorPosition.lineIndex > it.startPosition.lineIndex
      }
      else {
        it.cursorPosition == state.cursorPosition
      }
      cursorMatches && isSameLineText(it.text.removeSuffix("\n"), state.text)
    }
    if (prediction != null) {
      lastConfirmedEpochId = prediction.epochId
      while (predictionQueue.firstOrNull()?.let { it.id <= prediction.id } == true) {
        predictionQueue.removeFirst()
      }
      if (prediction.text.endsWith('\n')) isPredictionSuspended = false
      return true
    }
    return previousState != null && previousState.isLinePresent == state.isLinePresent &&
           previousState.cursorPosition == state.cursorPosition && isSameLineText(previousState.text, state.text)
  }

  private fun isSameLineText(first: String, second: String): Boolean {
    if (!isAlternateBuffer) return first == second
    val width = hardRightBorder!!.columnIndex - realLineState!!.startPosition.columnIndex
    return first.padEnd(width) == second.padEnd(width)
  }

  private fun resetPredictions() {
    rollbackJob?.cancel()
    rollbackJob = null
    predictionQueue.clear()
    if (realLineState != null) editableTextEndOffset = realLineState?.editableTextEndOffset
    realLineState = null
    lastShownPredictionId = 0
    activeEpochId++
    isPredictionSuspended = false
  }

  private fun getRealLineState(): RealLineState? {
    if (!isAlternateBuffer && realLineState == null) {
      realLineState = captureRealLineState(outputModel.getCursorPosition().copy(columnIndex = 0))
    }
    return realLineState
  }

  private fun updateRealEditableTextEndOffset(previousState: RealLineState?) {
    if (isAlternateBuffer || previousState == null) return
    val state = realLineState ?: return
    if (!state.isLinePresent || state.cursorPosition.lineIndex != state.startPosition.lineIndex) {
      realLineState = state.copy(editableTextEndOffset = null)
      return
    }

    val cursorOffset = state.cursorPosition.columnIndex - state.startPosition.columnIndex
    val previousCursorOffset = previousState.cursorPosition.columnIndex - previousState.startPosition.columnIndex
    val previousEndOffset = previousState.editableTextEndOffset ?: previousCursorOffset
    val textDelta = state.text.length - previousState.text.length
    val change = if (textDelta >= 0) {
      minOf(textDelta, (cursorOffset - previousCursorOffset).coerceAtLeast(0))
    }
    else {
      var changeStart = 0
      while (changeStart < state.text.length && state.text[changeStart] == previousState.text[changeStart]) changeStart++
      if (cursorOffset < previousCursorOffset) changeStart = minOf(changeStart, cursorOffset)
      -minOf(-textDelta, (previousEndOffset - changeStart).coerceAtLeast(0))
    }
    realLineState = state.copy(
      editableTextEndOffset = maxOf(cursorOffset, minOf(state.text.length, previousEndOffset + change)),
    )
  }

  private fun scheduleRollbackJob() {
    rollbackJob?.cancel()
    rollbackJob = null
    if (predictionQueue.isEmpty()) return

    rollbackJob = coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      delay(PREDICTION_TIMEOUT_MS.milliseconds)
      rollbackJob = null
      applyPendingUpdates()
    }
  }

  private fun restoreRealLine() {
    val state = realLineState ?: return
    if (!state.isPredictionShown) return

    val lineIndex = TerminalLineIndex.of(state.startPosition.lineIndex)
    val lineStart = outputModel.getStartOfLine(lineIndex)
    val lineEnd = outputModel.getEndOfLine(lineIndex)
    val replaceEnd = if (isAlternateBuffer) {
      (lineStart + hardRightBorder!!.columnIndex.toLong()).coerceAtMost(lineEnd)
    }
    else if (!state.hasLineBreak && lineIndex < outputModel.lastLineIndex) {
      outputModel.getStartOfLine(lineIndex + 1)
    }
    else {
      lineEnd
    }
    val screenTopLine = outputModel.getLineByOffset(outputModel.screenTopOffset)
    val event = TerminalContentUpdatedEvent(
      text = outputModel.getText(lineStart, outputModel.endOffset).toString(),
      styles = outputModel.getStylesInRange(lineStart, outputModel.endOffset).map { it.toDto() },
      osc8Hyperlinks = outputModel.getHyperlinksInRange(lineStart, outputModel.endOffset),
      startLineLogicalIndex = state.startPosition.lineIndex,
      cursorLogicalLineIndex = state.cursorPosition.lineIndex,
      cursorColumnIndex = state.cursorPosition.columnIndex,
      screenTopLogicalLineIndex = screenTopLine.toAbsolute(),
      screenTopColumnIndex = (outputModel.screenTopOffset - outputModel.getStartOfLine(screenTopLine)).toInt(),
    ).replaceText(state.startPosition.columnIndex, (replaceEnd - lineStart).toInt(), state.text, state.styles, state.hyperlinks)
    updateOutputModel { outputModel.updateContent(event) }
  }

  private fun updateRealLineState(event: TerminalContentUpdatedEvent) {
    val state = realLineState ?: return
    val cursorPosition = TerminalLogicalPosition(event.cursorLogicalLineIndex, event.cursorColumnIndex)
    val relativeLineIndex = state.startPosition.lineIndex - event.startLineLogicalIndex
    if (relativeLineIndex < 0) {
      realLineState = state.copy(hasLineBreak = true, isLinePresent = true).withCursorPosition(cursorPosition)
      return
    }

    val lineStart = event.findLineStartOffset(relativeLineIndex)
    if (lineStart == null) {
      realLineState = state.copy(
        text = "",
        styles = emptyList(),
        hyperlinks = emptyList(),
        hasLineBreak = false,
        isLinePresent = false,
      ).withCursorPosition(cursorPosition)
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
      styles = event.styles.mapNotNull { style ->
        val start = maxOf(style.startOffset, startOffset.toLong())
        val end = minOf(style.endOffset, endOffset.toLong())
        if (start < end) style.copy(startOffset = start - startOffset, endOffset = end - startOffset) else null
      },
      hyperlinks = event.osc8Hyperlinks.mapNotNull { link ->
        val start = maxOf(link.startOffset, startOffset.toLong())
        val end = minOf(link.endOffset, endOffset.toLong())
        if (start < end) link.copy(startOffset = start - startOffset, endOffset = end - startOffset) else null
      },
      hasLineBreak = lineBreak != -1,
      isLinePresent = true,
    ).withCursorPosition(cursorPosition)
  }

  private fun RealLineState.withCursorPosition(position: TerminalLogicalPosition): RealLineState {
    val cursorColumn = if (isAlternateBuffer) minOf(position.columnIndex, hardRightBorder!!.columnIndex) else position.columnIndex
    return copy(
      text = if (position.lineIndex == startPosition.lineIndex) {
        text.padEnd((cursorColumn - startPosition.columnIndex).coerceAtLeast(0))
      }
      else text,
      cursorPosition = position,
      hasLineBreak = hasLineBreak || position.lineIndex > startPosition.lineIndex,
      isLinePresent = isLinePresent || position.lineIndex >= startPosition.lineIndex,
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

    val lineStart = requireNotNull(event.findLineStartOffset(relativeLineIndex))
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

  private fun handleOperation(operation: TerminalTypeAheadOperation) {
    if (isPredictionSuspended) return

    val state = getLastLogicalState()
    if (state == null) {
      recordPrediction(null)
      return
    }
    val boundary = if (isAlternateBuffer) hardRightBorder?.copy(lineIndex = state.startPosition.lineIndex) else null
    val operations = TerminalTypeAheadOperations(state, boundary, isAlternateBuffer)
    val cursorOffset = state.cursorPosition.columnIndex - state.startPosition.columnIndex
    val endOffset = editableTextEndOffset ?: cursorOffset
    val selectedOperation = when (operation) {
      is TerminalTypeAheadOperation.Insert -> {
        if (!isAlternateBuffer && (cursorOffset >= endOffset || cursorOffset >= state.text.length)) {
          TerminalTypeAheadOperation.Overwrite(operation.text)
        }
        else operation
      }
      is TerminalTypeAheadOperation.Overwrite, TerminalTypeAheadOperation.Backspace, TerminalTypeAheadOperation.Delete -> operation
    }
    val prediction = operations.predict(selectedOperation)
    recordPrediction(prediction)
    if (!isAlternateBuffer && prediction != null) {
      val newCursorOffset = prediction.cursorPosition.columnIndex - prediction.startPosition.columnIndex
      val change = when (selectedOperation) {
        is TerminalTypeAheadOperation.Insert -> selectedOperation.text.length
        is TerminalTypeAheadOperation.Overwrite -> 0
        TerminalTypeAheadOperation.Backspace -> newCursorOffset - cursorOffset
        TerminalTypeAheadOperation.Delete -> {
          -minOf(state.text.length - prediction.text.length, (endOffset - cursorOffset).coerceAtLeast(0))
        }
      }
      editableTextEndOffset = maxOf(newCursorOffset, endOffset + change)
    }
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
      if (realLineState == null) {
        realLineState = captureRealLineState(outputModel.getCursorPosition().copy(columnIndex = 0))
      }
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
      editableTextEndOffset = null
      isPredictionSuspended = true
    }
    applyPredictions()
    scheduleRollbackJob()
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
    val cursorPosition = outputModel.getCursorPosition()
    return RealLineState(
      startPosition = startPosition,
      text = outputModel.getText(startOffset, endOffset).toString(),
      styles = outputModel.getStylesInRange(startOffset, endOffset).map { it.toDto() },
      hyperlinks = outputModel.getHyperlinksInRange(startOffset, endOffset),
      cursorPosition = cursorPosition,
      editableTextEndOffset = if (isAlternateBuffer) null else {
        maxOf(editableTextEndOffset ?: 0, cursorPosition.columnIndex - startPosition.columnIndex)
      },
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
      if (cursorPosition.columnIndex > boundary.columnIndex) return null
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
    val styles: List<StyleRangeDto>,
    val hyperlinks: List<Osc8HyperlinkDto>,
    val cursorPosition: TerminalLogicalPosition,
    val editableTextEndOffset: Int?,
    /** Whether the logical line has a separator after it in the real model. */
    val hasLineBreak: Boolean,
    /** False when a content update removes the tracked line. */
    val isLinePresent: Boolean = true,
    var isPredictionShown: Boolean = false,
  )

  companion object {
    private val LOG = logger<TerminalTypeAheadOutputModelControllerV3>()
    private const val PREDICTION_TIMEOUT_MS = 500
  }
}
