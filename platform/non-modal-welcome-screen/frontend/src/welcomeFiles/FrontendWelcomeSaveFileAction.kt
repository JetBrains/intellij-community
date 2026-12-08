// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.frontend.welcomeFiles

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.project.DumbAwareAction

/**
 * Saves the Home file of an editor tab to a target the user selects. The editor tab menu shows the action.
 * The action finds the Home file with [getWelcomeFile].
 * [FrontendWelcomeFilesService] runs the save dialog on the backend.
 */
internal class FrontendWelcomeSaveFileAction : DumbAwareAction(), ActionRemoteBehaviorSpecification.Frontend {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = e.project
    if (project == null) {
      e.presentation.isEnabledAndVisible = false
      return
    }
    val file = getWelcomeFile(project, e)
    e.presentation.isEnabledAndVisible = file != null && !FrontendWelcomeFilesService.getInstance(project).isSaving(file)
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = getWelcomeFile(project, e) ?: return
    FrontendWelcomeFilesService.getInstance(project).saveAs(listOf(file))
  }
}
