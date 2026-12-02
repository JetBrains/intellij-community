package com.intellij.terminal.frontend.view.typeahead.v3

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils.isReworkedTerminalEditor
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel

internal class TerminalTypeAheadEpoch(
  private val project: Project,
  private val outputModel: MutableTerminalOutputModel,
  private val hardEndBoundary: TerminalLogicalPosition,
  var startEditableZone: TerminalLogicalPosition? = null,
  var endEditableZone: TerminalLogicalPosition? = null,
) {
  var isTentative = true
  private set

  private val predictions: ArrayDeque<TerminalTypeAheadEditableState> = ArrayDeque()

  fun applyPrediction(prediction: TerminalTypeAheadEditableState): Boolean {
    predictions.addLast(prediction)

    if (!isTentative) {
      return applyLatestPredictionToModel()
    }
    return false
  }

  fun confirmPredictions(event: TerminalContentUpdatedEvent): TypeAheadConfirmationResult {
    //TODO: update editable zone by last confirmed event
    return TypeAheadConfirmationResult.AllConfirmed
  }

  private fun applyLatestPredictionToModel(): Boolean {
    var status = false
    outputModel.withTypeAhead {
      updateOutputModel {
        val state = predictions.last()
        status = true
        //TODO: apply last state to the output model
      }
    }
    return status
  }

  private fun updateOutputModel(update: Runnable) {
    val lookup = LookupManager.getInstance(project).activeLookup
    if (lookup != null && lookup.editor.isReworkedTerminalEditor) {
      lookup.performGuardedChange(update)
    }
    else {
      update.run()
    }
  }
}

internal sealed class TypeAheadConfirmationResult {
  data object AllConfirmed : TypeAheadConfirmationResult()

  data object PartiallyConfirmed : TypeAheadConfirmationResult()

  data object MismatchHappened : TypeAheadConfirmationResult()
}
