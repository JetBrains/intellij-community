package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.idea.AppMode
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
  private val handler: TerminalTypeAheadBufferHandler,
  private val terminalWidth: () -> Int,
  private val enableInMonolith: Boolean = false,
) : TerminalTypeAheadOutputModelController {
  override val model: MutableTerminalOutputModel = outputModel
  private val predictionQueue: ArrayDeque<TerminalTypeAheadPrediction> = ArrayDeque()
  private var realState: TerminalTypeAheadRealState? = null
  private var lastConfirmedEpochId: Int = 0
  private var activeEpochId: Int = 1
  private var lastPredictionId: Int = 0
  private var lastShownPredictionId: Int = 0
  private var isPredictionSuspended: Boolean = false
  private var rollbackJob: Job? = null

  init {
    logDebug { "Controller created: handler=${handler.javaClass.simpleName}" }
  }

  private fun isTypeAheadEnabled(): Boolean {
    return !AppMode.isMonolith() || enableInMonolith
  }

  override fun type(string: String) {
    if (string.isEmpty()) return
    if (!isTypeAheadEnabled()) {
      logDebug { "Skipping typing prediction: typeahead is disabled for this context" }
      return
    }
    if (isPredictionSuspended) {
      logDebug { "Skipping typing prediction while suspended: inputLength=${string.length}" }
      return
    }
    logDebug { "Typing received: inputLength=${string.length}, enter=${string == "\n"}" }

    val state = getLastLogicalState()
    val prediction = when {
      state == null -> null
      string == "\n" -> handler.predictEnter(state)
      else -> handler.predictTyping(state, string)
    }
    recordPrediction(prediction)
  }

  override fun backspace() {
    if (!isTypeAheadEnabled()) {
      logDebug { "Skipping Backspace prediction: typeahead is disabled for this context" }
      return
    }
    if (isPredictionSuspended) {
      logDebug { "Skipping Backspace while suspended" }
      return
    }
    val state = getLastLogicalState()
    recordPrediction(if (state != null) handler.predictBackspace(state) else null)
  }

  override fun updateContent(event: TerminalContentUpdatedEvent) {
    logDebug {
      "Content update received: startLine=${event.startLineLogicalIndex}, length=${event.text.length}, " +
      "cursor=${event.cursorLogicalLineIndex}:${event.cursorColumnIndex}"
    }
    val previousState = realState
    updateRealState(event)
    realState?.let { handler.onRealStateUpdated(it) }
    val relativeLineIndex = previousState?.let { it.region.startPosition.lineIndex - event.startLineLogicalIndex }
    val isLineRemoved = relativeLineIndex != null && relativeLineIndex >= 0 && event.findLineStartOffset(relativeLineIndex) == null
    if (isLineRemoved || !confirmPredictions(previousState)) {
      if (isLineRemoved) logDebug { "Mismatch: the content update removed the tracked line" }
      if (previousState != null && event.startLineLogicalIndex > previousState.region.startPosition.lineIndex) {
        restoreRealLine()
      }
      resetPredictions("content mismatch")
      updateOutputModel { outputModel.updateContent(event) }
      logDebug { "Applied real content after the mismatch" }
      return
    }

    val prediction = predictionQueue.lastOrNull { it.epochId <= lastConfirmedEpochId }
    if (prediction == null && previousState != null && event.startLineLogicalIndex > previousState.region.startPosition.lineIndex) {
      restoreRealLine()
    }
    val displayEvent = if (prediction != null) preserveShownPrediction(event, prediction) else event
    updateOutputModel { outputModel.updateContent(displayEvent) }
    lastShownPredictionId = prediction?.id ?: 0
    logDebug { "Applied content update: preservedPrediction=${prediction?.id}" }
    if (predictionQueue.isEmpty() && !isPredictionSuspended) clearFinishedRegion()
    scheduleRollbackJob()
  }

  override fun updateCursorPosition(event: TerminalCursorPositionChangedEvent) {
    logDebug { "Cursor update received: cursor=${event.logicalLineIndex}:${event.columnIndex}" }
    val previousState = realState
    realState = realState?.withCursorPosition(TerminalLogicalPosition(event.logicalLineIndex, event.columnIndex))
    realState?.let { handler.onRealStateUpdated(it) }
    if (!confirmPredictions(previousState)) {
      restoreRealLine()
      resetPredictions("cursor mismatch")
      updateOutputModel { outputModel.updateCursorPosition(event.logicalLineIndex, event.columnIndex) }
      logDebug { "Applied real cursor after the mismatch" }
      return
    }
    if (predictionQueue.isEmpty()) {
      restoreRealLine()
      lastShownPredictionId = 0
      if (!isPredictionSuspended) clearFinishedRegion()
    }
    applyPredictions()
    if (lastShownPredictionId == 0) {
      updateOutputModel { outputModel.updateCursorPosition(event.logicalLineIndex, event.columnIndex) }
      logDebug { "Applied real cursor without a prediction overlay" }
    }
    scheduleRollbackJob()
  }

  override fun applyPendingUpdates() {
    logDebug { "Flushing pending updates" }
    restoreRealLine()
    resetPredictions("pending updates flushed")
  }

  private fun confirmPredictions(previousState: TerminalTypeAheadRealState?): Boolean {
    val state = realState ?: return true
    if (!state.isLinePresent) {
      logDebug { "Mismatch: the tracked line is absent, start=${state.region.startPosition}" }
      return false
    }
    if (state.region.endColumn != null && state.cursorPosition.lineIndex != state.region.startPosition.lineIndex) {
      logDebug { "Mismatch: the cursor left the bounded region, start=${state.region.startPosition}, cursor=${state.cursorPosition}" }
      return false
    }
    logDebug {
      "Checking predictions: start=${state.region.startPosition}, cursor=${state.cursorPosition}, " +
      "length=${state.text.length}, hasLineBreak=${state.hasLineBreak}"
    }

    val prediction = predictionQueue.firstOrNull {
      if (it.startPosition != state.region.startPosition) {
        logDebug { "Candidate did not match: prediction=${it.id}, epoch=${it.epochId}, start=${it.startPosition}, reason=start differs" }
        return@firstOrNull false
      }
      val cursorMatches = if (it.text.endsWith('\n')) {
        state.hasLineBreak && state.cursorPosition.lineIndex > it.startPosition.lineIndex
      }
      else {
        it.cursorPosition == state.cursorPosition
      }
      val matches = cursorMatches && isSameLineText(it.text.removeSuffix("\n"), state.text)
      if (!matches) {
        logDebug {
          "Candidate did not match: prediction=${it.id}, epoch=${it.epochId}, cursor=${it.cursorPosition}, " +
          "length=${it.text.length}, hasLineBreak=${it.text.endsWith('\n')}, " +
          "reason=${if (cursorMatches) "text differs" else "cursor or transition differs"}"
        }
      }
      matches
    }
    if (prediction != null) {
      logDebug {
        "Prediction confirmed: prediction=${prediction.id}, epoch=${prediction.epochId}, " +
        "trustedEpoch=$lastConfirmedEpochId->${prediction.epochId}; removing the queue prefix through this prediction"
      }
      lastConfirmedEpochId = prediction.epochId
      while (predictionQueue.firstOrNull()?.let { it.id <= prediction.id } == true) {
        predictionQueue.removeFirst()
      }
      if (prediction.text.endsWith('\n')) {
        isPredictionSuspended = false
        logDebug { "Prediction resumed after the confirmed line transition" }
      }
      return true
    }
    val unchanged = previousState != null && previousState.isLinePresent == state.isLinePresent &&
                    previousState.cursorPosition == state.cursorPosition && isSameLineText(previousState.text, state.text)
    logDebug {
      if (unchanged) "No candidate matched; the real region is unchanged"
      else "Mismatch: no candidate matched the changed real state, previousCursor=${previousState?.cursorPosition}, " +
           "previousLength=${previousState?.text?.length}"
    }
    return unchanged
  }

  private fun isSameLineText(first: String, second: String): Boolean {
    val region = realState?.region ?: return first == second
    val endColumn = region.endColumn ?: return first == second
    val width = endColumn - region.startPosition.columnIndex
    return first.padEnd(width) == second.padEnd(width)
  }

  private fun resetPredictions(reason: String) {
    logDebug { "Resetting predictions: reason=$reason, epoch=$activeEpochId->${activeEpochId + 1}" }
    rollbackJob?.cancel()
    rollbackJob = null
    predictionQueue.clear()
    clearFinishedRegion()
    lastShownPredictionId = 0
    activeEpochId++
    isPredictionSuspended = false
  }

  private fun clearFinishedRegion() {
    realState = realState?.takeIf { it.isLinePresent && it.cursorPosition.lineIndex == it.region.startPosition.lineIndex }
  }

  private fun scheduleRollbackJob() {
    if (rollbackJob != null) logDebug { "Cancelling the previous rollback timer" }
    rollbackJob?.cancel()
    rollbackJob = null
    if (predictionQueue.isEmpty()) {
      logDebug { "No rollback timer needed: the queue is empty" }
      return
    }

    logDebug { "Scheduling rollback: delayMs=$PREDICTION_TIMEOUT_MS, firstPrediction=${predictionQueue.first().id}" }
    rollbackJob = coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      delay(PREDICTION_TIMEOUT_MS.milliseconds)
      rollbackJob = null
      logDebug { "Rollback timeout expired" }
      applyPendingUpdates()
    }
  }

  private fun restoreRealLine() {
    val state = realState ?: return
    if (lastShownPredictionId == 0) return

    logDebug { "Restoring the real line: start=${state.region.startPosition}, cursor=${state.cursorPosition}, length=${state.text.length}" }
    val lineIndex = TerminalLineIndex.of(state.region.startPosition.lineIndex)
    val lineStart = outputModel.getStartOfLine(lineIndex)
    val lineEnd = outputModel.getEndOfLine(lineIndex)
    val replaceEnd = if (state.region.endColumn != null) {
      (lineStart + state.region.endColumn.toLong()).coerceAtMost(lineEnd)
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
      startLineLogicalIndex = state.region.startPosition.lineIndex,
      cursorLogicalLineIndex = state.cursorPosition.lineIndex,
      cursorColumnIndex = state.cursorPosition.columnIndex,
      screenTopLogicalLineIndex = screenTopLine.toAbsolute(),
      screenTopColumnIndex = (outputModel.screenTopOffset - outputModel.getStartOfLine(screenTopLine)).toInt(),
    ).replaceText(state.region.startPosition.columnIndex, (replaceEnd - lineStart).toInt(), state.text, state.styles, state.hyperlinks)
    updateOutputModel { outputModel.updateContent(event) }
  }

  private fun updateRealState(event: TerminalContentUpdatedEvent) {
    val state = realState ?: return
    val cursorPosition = TerminalLogicalPosition(event.cursorLogicalLineIndex, event.cursorColumnIndex)
    val relativeLineIndex = state.region.startPosition.lineIndex - event.startLineLogicalIndex
    if (relativeLineIndex < 0) {
      realState = state.copy(hasLineBreak = true, isLinePresent = true).withCursorPosition(cursorPosition)
      logDebug { "Real update starts below the tracked line; retaining its text, cursor=$cursorPosition" }
      return
    }

    val lineStart = event.findLineStartOffset(relativeLineIndex)
    if (lineStart == null) {
      realState = state.copy(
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
    val startOffset = lineStart + minOf(state.region.startPosition.columnIndex, lineEnd - lineStart)
    val endOffset = if (state.region.endColumn != null) {
      lineStart + minOf(state.region.endColumn, lineEnd - lineStart)
    }
    else {
      lineEnd
    }
    realState = state.copy(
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

  private fun TerminalTypeAheadRealState.withCursorPosition(position: TerminalLogicalPosition): TerminalTypeAheadRealState {
    val cursorColumn = minOf(position.columnIndex, region.endColumn ?: position.columnIndex)
    return copy(
      text = if (isLinePresent && position.lineIndex == region.startPosition.lineIndex) {
        text.padEnd((cursorColumn - region.startPosition.columnIndex).coerceAtLeast(0))
      }
      else text,
      cursorPosition = position,
      hasLineBreak = hasLineBreak || position.lineIndex > region.startPosition.lineIndex,
    )
  }

  private fun preserveShownPrediction(
    event: TerminalContentUpdatedEvent,
    prediction: TerminalTypeAheadPrediction,
  ): TerminalContentUpdatedEvent {
    logDebug { "Preserving the prediction in a real update: prediction=${prediction.id}, epoch=${prediction.epochId}" }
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
    val endColumn = requireNotNull(realState).region.endColumn
    val replaceEnd = if (endColumn != null) {
      lineStart + minOf(endColumn, lineEnd - lineStart)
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

  private fun recordPrediction(prediction: TerminalTypeAheadPrediction?) {
    if (isPredictionSuspended) return
    if (prediction == null) {
      isPredictionSuspended = true
      logDebug { "Prediction suspended: no supported candidate" }
      return
    }
    check(activeEpochId > 0)

    val lineBreakIndex = prediction.text.indexOf('\n')
    if (lineBreakIndex == -1) {
      appendPrediction(prediction)
    }
    else {
      require(lineBreakIndex == prediction.text.lastIndex)
      if (requireNotNull(realState).region.endColumn != null) {
        appendPrediction(prediction.copy(
          text = prediction.text.dropLast(1),
        ))
      }
      else {
        appendPrediction(prediction)
      }
      activeEpochId++
      isPredictionSuspended = true
      logDebug {
        "Epoch advanced after a line transition: epoch=${activeEpochId - 1}->$activeEpochId, " +
        "prediction=$lastPredictionId; prediction suspended"
      }
    }
    applyPredictions()
    scheduleRollbackJob()
  }

  private fun appendPrediction(prediction: TerminalTypeAheadPrediction) {
    predictionQueue.addLast(prediction.copy(
      id = ++lastPredictionId,
      epochId = activeEpochId,
    ))
    logDebug {
      "Prediction queued: prediction=$lastPredictionId, epoch=$activeEpochId, start=${prediction.startPosition}, " +
      "cursor=${prediction.cursorPosition}, length=${prediction.text.length}, " +
      "hasLineBreak=${prediction.text.endsWith('\n')}, tentative=${activeEpochId > lastConfirmedEpochId}"
    }
  }

  private fun applyPredictions() {
    val prediction = predictionQueue.lastOrNull {
      it.epochId <= lastConfirmedEpochId && it.id > lastShownPredictionId
    }
    if (prediction == null) {
      logDebug { "No new trusted prediction to display" }
      return
    }
    val update = handler.prepareModelUpdate(prediction, outputModel)
    outputModel.withTypeAhead {
      updateOutputModel {
        outputModel.replaceContent(update.offset, update.length, update.text, update.styles)
        outputModel.updateCursorPosition(outputModel.logicalPositionToOffset(update.cursorPosition))
      }
    }
    lastShownPredictionId = prediction.id
    logDebug { "Prediction displayed: prediction=${prediction.id}, epoch=${prediction.epochId}" }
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

  private inline fun logDebug(message: () -> String) {
    if (LOG.isDebugEnabled) {
      LOG.debug(
        "[controller=${Integer.toHexString(System.identityHashCode(this))}, handler=${handler.javaClass.simpleName}, " +
        "activeEpoch=$activeEpochId, trustedEpoch=$lastConfirmedEpochId, queued=${predictionQueue.size}, " +
        "shown=$lastShownPredictionId, suspended=$isPredictionSuspended] ${message()}"
      )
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

    val lineStart = outputModel.getStartOfLine(lineIndex)
    val lineEnd = outputModel.getEndOfLine(lineIndex)
    val text = outputModel.getText(lineStart, lineEnd).toString()
    val region = handler.initializeRegion(text, cursorPosition, terminalWidth())
    val startOffset = (lineStart + region.startPosition.columnIndex.toLong()).coerceAtMost(lineEnd)
    val endOffset = if (region.endColumn != null) (lineStart + region.endColumn.toLong()).coerceAtMost(lineEnd) else lineEnd
    val state = TerminalTypeAheadRealState(
      region = region,
      text = outputModel.getText(startOffset, endOffset).toString(),
      styles = outputModel.getStylesInRange(startOffset, endOffset).map { it.toDto() },
      hyperlinks = outputModel.getHyperlinksInRange(startOffset, endOffset),
      cursorPosition = cursorPosition,
      hasLineBreak = lineIndex < outputModel.lastLineIndex,
      isLinePresent = true,
    ).withCursorPosition(cursorPosition)
    realState = state
    handler.onRealStateUpdated(state)
    logDebug { "Initialized the tracked region: region=$region, cursor=$cursorPosition, length=${state.text.length}" }

    return TerminalTypeAheadPrediction(
      id = 0,
      epochId = activeEpochId,
      startPosition = region.startPosition,
      text = state.text,
      cursorPosition = cursorPosition,
    )
  }

  companion object {
    private val LOG = logger<TerminalTypeAheadOutputModelControllerV3>()
    private const val PREDICTION_TIMEOUT_MS = 500
  }
}
