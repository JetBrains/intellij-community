package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAheadOutputModelController
import com.intellij.terminal.frontend.view.typeahead.getCursorPosition
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils.isReworkedTerminalEditor
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCursorPositionChangedEvent
import org.jetbrains.plugins.terminal.view.TerminalLineIndex
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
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
    TODO("not implemented")
  }

  override fun updateCursorPosition(event: TerminalCursorPositionChangedEvent) {
    TODO("not implemented")
  }

  override fun applyPendingUpdates() {
    TODO("not implemented")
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

    recordPrediction(state.copy(
      text = state.text + '\n',
      cursorPosition = TerminalLogicalPosition(state.startPosition.lineIndex + 1, 0),
    ))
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
    predictionQueue.addLast(prediction.copy(
      id = ++lastPredictionId,
      epochId = activeEpochId,
    ))
  }

  private fun applyPredictions() {
    val prediction = predictionQueue.lastOrNull {
      it.epochId <= lastConfirmedEpochId && it.id > lastShownPredictionId
    } ?: return
    lastShownPredictionId = prediction.id
    applyPredictionToModel(prediction)
  }

  private fun applyPredictionToModel(prediction: TerminalTypeAheadPrediction) {
    outputModel.withTypeAhead {
      updateOutputModel {
        // TODO: Apply the predicted state to the output model.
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
    val cursorPosition = prediction?.cursorPosition ?: outputModel.getCursorPosition()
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
  companion object {
    private val LOG = logger<TerminalTypeAheadOutputModelControllerV3>()
  }
}
