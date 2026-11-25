// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.xray.frontend.impl.action

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.xray.frontend.impl.service.XRayModeService

internal class XRayPeekExtended: DumbAwareAction() {
  override fun actionPerformed(e: AnActionEvent) {}
  override fun update(e: AnActionEvent) {
    e.presentation.isEnabled = XRayModeService.getInstance().isHoldActive()
  }
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}
