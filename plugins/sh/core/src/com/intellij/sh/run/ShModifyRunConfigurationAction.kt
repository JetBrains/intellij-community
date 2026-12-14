// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.ide.TrustedFiles
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.project.DumbAwareAction
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus

/**
 * Opens the Shell Script run configuration of the current file in the editor dialog. The Run gutter icon of a shell file shows the action
 * after [ShRunFileAction]. The action is available only where [ShRunConfigurationStarter] exists.
 *
 * Like [ShRunFileAction], the action is performed on the backend in remote development.
 */
@ApiStatus.Internal
class ShModifyRunConfigurationAction : DumbAwareAction(), ActionRemoteBehaviorSpecification.BackendOnly {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val starter = e.project?.getService(ShRunConfigurationStarter::class.java)
    val file = e.getData(CommonDataKeys.PSI_FILE)
    e.presentation.isEnabledAndVisible =
      starter != null && file != null && ShRunFileAction.isEnabled(e) && starter.canConfigure(file)
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return
    val virtualFile = psiFile.virtualFile ?: return
    if (!TrustedFiles.isTrusted(virtualFile, project)) return
    val starter = project.getService(ShRunConfigurationStarter::class.java) ?: return
    ShRunFileScope.getInstance(project).coroutineScope.launch(ClientId.current.asContextElement()) {
      starter.edit(psiFile)
    }
  }

  companion object {
    const val ID: String = "modifyShellRunConfigurationAction"
  }
}
