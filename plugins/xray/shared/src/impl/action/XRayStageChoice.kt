// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.shared.impl.action

import com.intellij.codeInsight.hints.InlayHintSettingsKey
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.NlsActions
import com.intellij.xray.shared.api.InlayHintStage
import com.intellij.xray.shared.api.XRayBundle
import com.intellij.xray.shared.api.stageName
import com.intellij.xray.shared.impl.service.XRayStageStore
import com.intellij.xray.shared.impl.service.stageWrites
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
data class XRayStageChoice(val stage: InlayHintStage, @NlsActions.ActionText val title: String)

@ApiStatus.Internal
fun xrayStageChoices(currentStage: InlayHintStage): List<XRayStageChoice> {
  return InlayHintStage.entries.filter { it != currentStage }.map { stage ->
    val promotion = stage.visibilityRank > currentStage.visibilityRank
    val key = if (promotion) "xray.inlay.menu.promote.to" else "xray.inlay.menu.demote.to"
    XRayStageChoice(stage, XRayBundle.message(key, stageName(stage)))
  }
}

@ApiStatus.Internal
fun applyStageChange(
  editor: Editor,
  key: InlayHintSettingsKey,
  stage: InlayHintStage,
  inlaySettingsDisplay: () -> Boolean,
): Boolean {

  val project = editor.project ?: return false
  val store = XRayStageStore.getInstanceOrNull() ?: return false

  CommandProcessor.getInstance().executeCommand(project, {
    val writes = stageWrites(key, stage, store::findStage)
    val previousStages = writes.mapValues { (writtenKey, _) -> store.getStage(writtenKey) }
    writes.forEach { (writtenKey, writtenStage) -> store.setStage(writtenKey, writtenStage) }

    UndoManager.getInstance(project).undoableActionPerformed(
      UndoInlayVisibilityChangeAction(editor.document, project, writes, previousStages)
    )

    if (stage == InlayHintStage.DISABLED) {
      NotificationGroupManager.getInstance().getNotificationGroup("X-Ray Inlay Visibility")
        .createNotification(XRayBundle.message("xray.inlay.undo.balloon", stageName(stage)),
                            NotificationType.INFORMATION)
        .addAction(NotificationAction.createSimpleExpiring(XRayBundle.message("xray.inlay.undo.action")) {
          val fileEditor = FileEditorManager.getInstance(project).selectedEditor
          val undo = UndoManager.getInstance(project)
          if (fileEditor != null && undo.isUndoAvailable(fileEditor)) undo.undo(fileEditor)
        })
        .addAction(NotificationAction.createSimpleExpiring(XRayBundle.message("xray.inlay.undo.open_settings")) {
          val _ = inlaySettingsDisplay()
        })
        .notify(project)
    }
  }, "", null, editor.document)

  return true
}
