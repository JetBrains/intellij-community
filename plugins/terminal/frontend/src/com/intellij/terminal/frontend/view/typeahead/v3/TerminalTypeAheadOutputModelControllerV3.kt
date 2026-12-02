package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAheadOutputModelController
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAheadSession
import com.intellij.terminal.frontend.view.typeahead.TerminalTypingPrediction
import com.intellij.terminal.frontend.view.typeahead.getCursorPosition
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCursorPositionChangedEvent
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel

internal class TerminalTypeAheadOutputModelControllerV3(
  private val project: Project,
  private val outputModel: MutableTerminalOutputModel,
  private val coroutineScope: CoroutineScope,
  private val enableInMonolith: Boolean = false,
) : TerminalTypeAheadOutputModelController {
  override val model: MutableTerminalOutputModel = outputModel
  private val epochs: ArrayDeque<TerminalTypeAheadSession> = ArrayDeque()

  override fun type(string: String) {
    handleTyping(string)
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

  private fun handleTyping(string: String){
    val epoch = getActiveEpoch()
    val prediction = TerminalTypingPrediction(epoch.cursorPosition, string, epoch.isTentative)
    epoch.applyPrediction(prediction)
  }

  private fun getActiveEpoch(): TerminalTypeAheadSession {
    return epochs.lastOrNull() ?: startNewEpoch()
  }

  private fun startNewEpoch(): TerminalTypeAheadSession {
    val epoch = createEpoch(getLastLogicalCursorPosition())
    epochs.add(epoch)
    return epoch
  }

  private fun removeConfirmedEpochs() {
    while(epochs.size > 1) {
      val oldestEpoch = epochs.first()
      if (oldestEpoch.predictionsCount != 0) return
      epochs.removeFirst()
    }
  }

  private fun createEpoch(initialCursorPosition: TerminalLogicalPosition = outputModel.getCursorPosition()): TerminalTypeAheadSession {
    val epoch = TerminalTypeAheadSession(
      project,
      outputModel,
      initialCursorPosition,
    )
    return epoch
  }

  private fun getLastLogicalCursorPosition(): TerminalLogicalPosition {
    if(epochs.isEmpty()) {
      return outputModel.getCursorPosition()
    }
    return epochs.last().cursorPosition
  }

  companion object {
    private val LOG = logger<TerminalTypeAheadOutputModelControllerV3>()
  }
}
