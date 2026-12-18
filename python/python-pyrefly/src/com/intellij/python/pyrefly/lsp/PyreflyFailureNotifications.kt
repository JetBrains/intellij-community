// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyrefly.lsp

import com.intellij.DynamicBundle
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspClientManagerListener
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.lsWidget.LspWidgetInternalService
import com.intellij.util.asDisposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val bundle = DynamicBundle(PyreflyFailureNotifications::class.java, "messages.PyreflyBundle")

/** Reports a failure of the bundled server while the LSP manager still holds the failed client. */
@Service(Service.Level.PROJECT)
internal class PyreflyFailureNotifications(project: Project, private val scope: CoroutineScope) : LspClientManagerListener {
  private val manager = LspClientManager.getInstance(project)
  private val notifications = mutableMapOf<LspClient, Notification>()

  init {
    manager.addListener(this, scope.asDisposable())
  }

  override fun serverStateChanged(lspClient: LspClient) {
    if (lspClient.descriptor !is AbstractPyreflyLspClientDescriptor) return
    when (lspClient.state) {
      LspServerState.Initializing, LspServerState.Running, LspServerState.ShutdownNormally -> return
      LspServerState.ShutdownUnexpectedly -> if (lspClient.descriptor.crashPolicy.maxRestarts == 0) reportFailure(lspClient)
    }
  }

  override fun serverRestartLimitReached(lspClient: LspClient) = reportFailure(lspClient)

  private fun reportFailure(client: LspClient) {
    val descriptor = client.descriptor as? AbstractPyreflyLspClientDescriptor ?: return
    if (descriptor.requiresInterpreter) return
    scope.launch(Dispatchers.EDT) {
      if (client !in manager.getClients(client.providerClass)) return@launch
      val notification = createNotification(client)
      notifications[client] = notification
      notification.notify(client.project)
    }
  }

  override fun clientRemoved(lspClient: LspClient) {
    if (lspClient.descriptor !is AbstractPyreflyLspClientDescriptor) return
    scope.launch(Dispatchers.EDT) { notifications.remove(lspClient)?.expire() }
  }

  private fun createNotification(client: LspClient): Notification {
    val name = client.descriptor.presentableName
    val title = if (client.initializeResult == null) bundle.getMessage("pyrefly.start.failed", name)
                else bundle.getMessage("pyrefly.stopped", name)
    val notification = NotificationGroupManager.getInstance().getNotificationGroup("Python LSP Tools")
      .createNotification(title, bundle.getMessage("pyrefly.code.insight.unavailable"), NotificationType.ERROR)
    val widget = service<LspWidgetInternalService>()
    notification.addAction(NotificationAction.createSimpleExpiring(LspBundle.message("action.RestartLspServerAction.text")) {
      if (client in manager.getClients(client.providerClass)) widget.restartLspClient(client)
    })
    widget.createShowErrorOutputAction(client)?.let(notification::addAction)
    return notification
  }
}
