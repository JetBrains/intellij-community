// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.whatsNew

import com.intellij.ide.DataManager
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.impl.HTMLEditorProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.updateSettings.impl.UpdateCheckerFacade
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.concurrency.await

private val LOG = logger<DefaultWhatsNewQueryHandler>()

/** Marks the project that opened from the welcome screen after the IJ Air block click. Air reads the key by this name. */
private val AIR_PROMO_PROJECT_KEY: Key<Boolean> = Key.create("whats.new.air.promo.project")

private const val AIR_PROMO_TOOLTIP_SHOWN_PROPERTY: String = "whats.new.air.promo.tooltip.shown"

/** The page request of the IJ Air block button. */
@ApiStatus.Internal
const val AIR_PROMO_REQUEST: String = "promo-get-some-air"

@ApiStatus.Internal
const val AIR_PROMO_ACTION_ID: String = "AgentThreads.MainToolbar.NewThread"

@ApiStatus.Internal
class DefaultWhatsNewQueryHandler @JvmOverloads constructor(
  private val project: Project,
  private val page: WhatsNewAirPromoPage = WhatsNewAirPromoPage(project),
) : HTMLEditorProvider.JsQueryHandler {
  internal fun forPage(page: WhatsNewAirPromoPage): DefaultWhatsNewQueryHandler = DefaultWhatsNewQueryHandler(project, page)

  override suspend fun query(id: Long, request: String): String = when (request) {
    AIR_PROMO_REQUEST -> {
      doAirPromo()
      "true"
    }
    else -> {
      LOG.info("unhandled request: ${request}")
      "false"
    }
  }

  // 2026.3 Air promo
  private suspend fun doAirPromo() {
    val welcomeScreenProject = page.welcomeScreenProject
    ApplicationManager.getApplication().messageBus.syncPublisher(WhatsNewAirPromoListener.TOPIC).blockClicked(page)
    if (welcomeScreenProject) {
      val connection = ApplicationManager.getApplication().messageBus.connect()
      connection.subscribe(ProjectManager.TOPIC, object : ProjectManagerListener {
        @Suppress("OVERRIDE_DEPRECATION", "removal")
        override fun projectOpened(openedProject: Project) {
          if (WelcomeScreenProjectProvider.isWelcomeScreenProject(openedProject)) return
          connection.disconnect()
          openedProject.putUserData(AIR_PROMO_PROJECT_KEY, true)
          service<CoreUiCoroutineScopeHolder>().coroutineScope.launch {
            showAgentSessionsTooltip(openedProject)
          }
        }
      })
      if (!performAction(IdeActions.ACTION_OPEN_FILE)) {
        connection.disconnect()
      }
    }
    else if (!performAction(AIR_PROMO_ACTION_ID)) {
      notifyAirMissing(project)
    }
    WhatsNewUsagesCollector.airPromoButtonClicked(project)
  }

  private suspend fun performAction(actionId: String): Boolean {
    val action = service<ActionManager>().getAction(actionId)
    if (action == null) {
      LOG.info("no '${actionId}' action")
      return false
    }
    val actionContext = SimpleDataContext.builder()
      .setParent(DataManager.getInstance().dataContextFromFocusAsync.await())
      .add(WhatsNewAirPromoPage.DATA_KEY, page)
      .build()
    withContext(Dispatchers.EDT) {
      action.actionPerformed(
        AnActionEvent.createEvent(action, actionContext, /*presentation =*/ null, WhatsNewUtil.PLACE, ActionUiKind.NONE, /*event =*/ null)
      )
    }
    return true
  }

  private suspend fun showAgentSessionsTooltip(project: Project) {
    val toolWindowManager = project.serviceAsync<ToolWindowManager>() as? ToolWindowManagerImpl ?: return
    toolWindowManager.awaitToolWindowsRegistered()

    withContext(Dispatchers.EDT) {
      if (project.isDisposed) {
        return@withContext
      }

      val toolWindow = toolWindowManager.getToolWindow("air.threads")
      if (toolWindow == null) {
        notifyAirMissing(project)
        return@withContext
      }

      val properties = PropertiesComponent.getInstance()
      if (properties.isTrueValue(AIR_PROMO_TOOLTIP_SHOWN_PROPERTY)) {
        return@withContext
      }
      properties.setValue(AIR_PROMO_TOOLTIP_SHOWN_PROPERTY, true)
      toolWindowManager.notifyByBalloon(toolWindow.id, MessageType.INFO, IdeBundle.message("whats.new.promo.air.tooltip"))
      ApplicationManager.getApplication().messageBus.syncPublisher(WhatsNewAirPromoListener.TOPIC).tooltipShown(project)
    }
  }

  private fun notifyAirMissing(project: Project) {
    UpdateCheckerFacade.getInstance().getNotificationGroupForIdeUpdateResults()
      .createNotification(IdeBundle.message("whats.new.promo.air.missing"), NotificationType.INFORMATION)
      .addAction(NotificationAction.createSimpleExpiring(IdeBundle.message("whats.new.promo.air.plugins")) {
        PluginManagerConfigurable.showPluginConfigurable(project, listOf(PluginId("com.intellij.air")))
      })
      .notify(project)
  }
}
