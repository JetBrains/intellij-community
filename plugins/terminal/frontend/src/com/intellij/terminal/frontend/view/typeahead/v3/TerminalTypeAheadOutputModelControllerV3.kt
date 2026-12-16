package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAheadOutputModelController
import com.intellij.terminal.frontend.view.typeahead.getCursorPosition
import com.intellij.terminal.frontend.view.typeahead.logicalPositionToOffset
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.plugins.terminal.block.output.TextStyleAdapter
import org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils.isReworkedTerminalEditor
import org.jetbrains.plugins.terminal.session.impl.StyleRange
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCursorPositionChangedEvent
import org.jetbrains.plugins.terminal.view.TerminalLineIndex
import org.jetbrains.plugins.terminal.view.TerminalOffset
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
        val styles = getStylesInRange(replaceOffset, minOf(replaceEndOffset, lineEnd, replaceOffset + textLength.toLong()))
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

  /** Clips existing styles to the range and returns offsets relative to [startOffset]. */
  private fun getStylesInRange(startOffset: TerminalOffset, endOffset: TerminalOffset): List<StyleRange> {
    if (startOffset >= endOffset) return emptyList()

    val documentStartOffset = (startOffset - outputModel.startOffset).toInt()
    val documentEndOffset = (endOffset - outputModel.startOffset).toInt()
    val highlightings = outputModel.getHighlightings()
    return buildList {
      for (index in highlightings.findHighlightingIndex(documentStartOffset) until highlightings.size) {
        val highlighting = highlightings[index]
        if (highlighting.startOffset >= documentEndOffset) break
        val adapter = highlighting.textAttributesProvider as? TextStyleAdapter ?: continue
        add(StyleRange(
          startOffset = (highlighting.startOffset.coerceAtLeast(documentStartOffset) - documentStartOffset).toLong(),
          endOffset = (highlighting.endOffset.coerceAtMost(documentEndOffset) - documentStartOffset).toLong(),
          style = adapter.style,
          ignoreContrastAdjustment = adapter.ignoreContrastAdjustment,
        ))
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
  companion object {
    private val LOG = logger<TerminalTypeAheadOutputModelControllerV3>()
  }
}
