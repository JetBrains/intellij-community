// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.backend.impl

import com.intellij.codeInsight.hints.InlayHintsRefresher
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.ProjectManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.xray.shared.api.InlayHintStage
import com.intellij.xray.shared.api.XRayStageListener

internal class XRayStageUpdateBackendListener : XRayStageListener {

  private fun refreshAllProjects() {
    ApplicationManager.getApplication().invokeLater {
      ProjectManager.getInstance().openProjects.forEach { InlayHintsRefresher.refreshAll(it, "X-Ray mode: stages changed") }
    }
  }

  override fun stagesChanged(key: String, stage: InlayHintStage) {
    if (IdeProductMode.isMonolith) return
    refreshAllProjects()
  }

  override fun stagesReloaded() {
    if (IdeProductMode.isMonolith) return
    refreshAllProjects()
  }
}
