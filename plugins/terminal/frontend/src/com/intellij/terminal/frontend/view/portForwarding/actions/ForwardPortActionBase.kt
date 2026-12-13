// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.view.portForwarding.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.NlsActions
import com.intellij.terminal.frontend.view.portForwarding.PortForwardingItem
import com.intellij.terminal.frontend.view.portForwarding.PortForwardingViewModel
import com.intellij.terminal.frontend.view.portForwarding.TerminalPortForwardingManager
import com.intellij.terminal.frontend.view.portForwarding.TerminalPortForwardingPersistenceService
import kotlinx.coroutines.launch
import java.util.function.Supplier

/**
 * Forwards the remote port of a [PortForwardingItem.NotForwarded] item and persists the port.
 * After a successful forwarding, it calls [onPortForwarded].
 */
internal abstract class ForwardPortActionBase(text: Supplier<@NlsActions.ActionText String>) : DumbAwareAction(text) {
  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val item = e.getData(PortForwardingItem.KEY) as? PortForwardingItem.NotForwarded ?: return
    val model = e.getData(PortForwardingViewModel.KEY) ?: return
    val manager = e.getData(TerminalPortForwardingManager.DATA_KEY) ?: return
    e.coroutineScope.launch {
      val localPort = manager.forwardPort(model.eelDescriptor, item.remotePort)
                      ?: return@launch
      TerminalPortForwardingPersistenceService.getInstanceOrNull(project)?.persistPort(item.remotePort)
      onPortForwarded(localPort)
    }
  }

  protected open fun onPortForwarded(localPort: Int) {
  }

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project != null
                                         && e.getData(PortForwardingItem.KEY) is PortForwardingItem.NotForwarded
                                         && e.getData(PortForwardingViewModel.KEY) != null
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}
