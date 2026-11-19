// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.shared.impl.action

import com.intellij.codeInsight.hints.InlayHintSettingsKey
import com.intellij.openapi.command.undo.BasicUndoableAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.xray.shared.api.InlayHintStage
import com.intellij.xray.shared.impl.service.XRayStageStore

internal class UndoInlayVisibilityChangeAction(
  document: Document,
  val project: Project,
  val key: InlayHintSettingsKey,
  val stage: InlayHintStage,
  val previousStage: InlayHintStage,
) :
  BasicUndoableAction(document) {
  override fun undo() {
    val store = XRayStageStore.getInstanceOrNull() ?: return
    store.setStage(key, previousStage)
  }

  override fun redo() {
    val store = XRayStageStore.getInstanceOrNull() ?: return
    store.setStage(key, stage)
  }
}
