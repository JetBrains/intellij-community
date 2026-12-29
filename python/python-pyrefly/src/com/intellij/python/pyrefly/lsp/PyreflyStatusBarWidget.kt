// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyrefly.lsp

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspClientManagerListener
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.lsWidget.LspWidgetInternalService
import com.intellij.python.lsp.core.PythonModeWidget
import com.intellij.util.cancelOnDispose
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.annotations.Nls

abstract class PyreflyStatusBarWidgetFactory(private val provider: Class<out LspIntegrationProvider>) : StatusBarWidgetFactory {
  protected abstract val serverName: @Nls String
  protected abstract fun clientFor(project: Project, file: VirtualFile): LspClient?

  override fun getId(): String = "PythonLsp"

  override fun getDisplayName(): String = pyreflyBundle.getMessage("pyrefly.widget.name")

  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = Widget(project, scope)

  private inner class Widget(project: Project, scope: CoroutineScope) :
    PythonModeWidget(project, scope, this@PyreflyStatusBarWidgetFactory) {
    private val manager = LspClientManager.getInstance(project)
    private val failures = project.service<PyreflyFailureNotifications>().failures

    init {
      manager.addListener(object : LspClientManagerListener {
        override fun clientAdded(lspClient: LspClient) = refresh(lspClient)
        override fun clientRemoved(lspClient: LspClient) = refresh(lspClient)
        override fun serverStateChanged(lspClient: LspClient) = refresh(lspClient)

        private fun refresh(client: LspClient) {
          if (client.providerClass == provider) update()
        }
      }, this)
      scope.launch {
        failures.collect { update() }
      }.cancelOnDispose(this)
    }

    override fun clientFor(file: VirtualFile): LspClient? = this@PyreflyStatusBarWidgetFactory.clientFor(project, file)

    override fun stateFor(client: LspClient?, version: String?): WidgetState {
      val name = if (version.isNullOrBlank()) serverName else "$serverName $version"
      val (tooltip, statusIcon) = when (client?.state) {
        LspServerState.Initializing -> pyreflyBundle.getMessage("pyrefly.widget.starting", name) to AllIcons.General.History
        LspServerState.Running -> pyreflyBundle.getMessage("pyrefly.widget.running", name) to AllIcons.Status.Success
        LspServerState.ShutdownNormally, null -> pyreflyBundle.getMessage("pyrefly.widget.stopped", name) to AllIcons.Actions.Pause
        LspServerState.ShutdownUnexpectedly -> {
          val failure = failures.value[client]
          if (failure != null) failure.title to AllIcons.General.Error
          else pyreflyBundle.getMessage("pyrefly.widget.restarting", name) to AllIcons.Actions.Refresh
        }
      }
      return WidgetState(tooltip, displayName, true).apply { icon = statusIcon }
    }

    override fun addServerActions(actions: DefaultActionGroup, client: LspClient?) {
      if (client == null) {
        actions.add(DumbAwareAction.create(pyreflyBundle.getMessage("pyrefly.widget.start"), AllIcons.Actions.Execute) {
          manager.startClientsIfNeeded(provider)
        })
      }
      else {
        val service = service<LspWidgetInternalService>()
        actions.add(service.createShowServerLogAction(client))
        val failed = client in failures.value
        if (failed) service.createShowErrorOutputAction(client)?.let(actions::add)
        if (failed || client.state == LspServerState.Running) {
          actions.add(DumbAwareAction.create(LspBundle.message("action.RestartLspServerAction.text"), AllIcons.Actions.Restart) {
            if (client in manager.getClients(provider)) service.restartLspClient(client)
          })
        }
      }
    }
  }
}
