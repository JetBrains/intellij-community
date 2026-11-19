// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.backend.impl

import com.intellij.codeInsight.hints.InlayHintsRefresher
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.ProjectManager
import com.intellij.xray.shared.api.InlayHintStage
import com.intellij.xray.shared.api.XRayMode
import com.intellij.xray.shared.api.XRayModeRemoteApi
import com.intellij.xray.shared.api.XRayModeState
import com.intellij.xray.shared.impl.service.XRayStageStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class XRayModeRemoteApiImpl: XRayModeRemoteApi {
  override suspend fun setMode(mode: XRayMode) {
    XRayModeState.getInstance().mode = mode
    withContext(Dispatchers.EDT) {
      for (project in ProjectManager.getInstance().openProjects) {
        if (!project.isDisposed) {
          InlayHintsRefresher.refreshAll(project, "X-Ray mode")
        }
      }
    }
  }

  override suspend fun setStage(key: String, stage: InlayHintStage) {
    withContext(Dispatchers.EDT) {
      XRayStageStore.getInstance().setStageByKey(key, stage)
    }
  }
}
