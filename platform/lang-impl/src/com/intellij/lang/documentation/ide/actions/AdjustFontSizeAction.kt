// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.actions

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.hint.HintManagerImpl.ActionToIgnore
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.project.DumbAware
import com.intellij.ui.showFontSizePopup
import javax.swing.JComponent

class AdjustFontSizeAction : AnAction(CodeInsightBundle.message("javadoc.adjust.font.size")), ActionToIgnore, DumbAware {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.getData(DOCUMENTATION_FONT_SIZE) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val fontSize = e.getData(DOCUMENTATION_FONT_SIZE) ?: return
    val anchor = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) as? JComponent ?: return
    showFontSizePopup(fontSize, anchor)
  }
}
