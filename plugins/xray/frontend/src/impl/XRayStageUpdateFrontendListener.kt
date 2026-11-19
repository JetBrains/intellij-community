// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.frontend.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.xray.frontend.impl.service.XRayModeService
import com.intellij.xray.shared.api.InlayHintStage
import com.intellij.xray.shared.api.XRayStageListener

internal class XRayStageUpdateFrontendListener : XRayStageListener {

  private fun refreshLater() {
    ApplicationManager.getApplication().invokeLater {
      XRayModeService.getInstance().refreshAllHints()
    }
  }

  override fun stagesChanged(key: String, stage: InlayHintStage) {
    if (IdeProductMode.isFrontend) {
      XRayModeService.getInstance().setStageToHost(key, stage)
    }
    refreshLater()
  }

  override fun stagesReloaded() = refreshLater()
}
