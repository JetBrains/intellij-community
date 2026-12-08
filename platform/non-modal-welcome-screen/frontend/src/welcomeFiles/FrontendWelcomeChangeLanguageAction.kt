// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.frontend.welcomeFiles

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.project.DumbAwareAction

/**
 * Changes the language of the Home file of an editor. The action shows the same popup as [WelcomeFileLanguageWidget].
 * [FrontendWelcomeFilesService] gets the languages from the backend and shows the popup.
 */
internal class FrontendWelcomeChangeLanguageAction : DumbAwareAction(), ActionRemoteBehaviorSpecification.Frontend {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = e.project
    e.presentation.isEnabledAndVisible = project != null && getWelcomeFile(project, e) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = getWelcomeFile(project, e) ?: return
    FrontendWelcomeFilesService.getInstance(project).showLanguagePopup(file)
  }
}
