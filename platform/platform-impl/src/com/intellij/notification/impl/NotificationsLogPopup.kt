// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.notification.impl

import com.intellij.icons.AllIcons
import com.intellij.notification.ActionCenter
import com.intellij.notification.impl.ui.NotificationsPanel
import com.intellij.notification.impl.widget.IdeNotificationArea
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.ui.ActiveComponent
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.popup.AbstractPopup
import com.intellij.ui.popup.PopupState
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Point
import javax.swing.JComponent
import javax.swing.JPanel

private const val POPUP_WIDTH = 420
private const val POPUP_HEIGHT = 600

/**
 * Shows the notification feed in a popup above the Notifications status bar widget.
 * The popup replaces the Notifications tool window while [isEnabled] is true.
 * The projects of one workspace share one popup, and the feed joins their notifications.
 * The feed panel stays registered between the popup shows, so it keeps the notification history.
 */
@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
internal class NotificationsLogPopup(private val workspace: Workspace) : Disposable {
  companion object {
    const val REGISTRY_KEY: String = "ide.notifications.status.bar.popup"

    @JvmStatic
    fun isEnabled(): Boolean = RegistryManager.getInstance().`is`(REGISTRY_KEY)

    fun getInstance(workspace: Workspace): NotificationsLogPopup = workspace.service()
  }

  private val popupState = PopupState.forPopup()
  private var panel: NotificationsPanel? = null
  private val registeredProjects = LinkedHashSet<Project>()

  /** The adapter for a legacy API that takes the project of the frame, see [LegacyWorkspaceHostApi]. */
  @OptIn(LegacyWorkspaceHostApi::class)
  private val frameProject: Project
    get() = workspace.hostProject

  @RequiresEdt
  fun show() {
    if (popupState.isShowing || popupState.isRecentlyHidden) {
      return
    }
    val panel = getOrCreatePanel()
    registerWorkspaceProjects(panel)
    val popup = createPopup(panel)
    popupState.prepareToShow(popup)
    showAboveWidget(popup)
  }

  @RequiresEdt
  fun toggle() {
    if (popupState.isShowing) {
      popupState.hidePopup()
    }
    else {
      show()
    }
  }

  private fun getOrCreatePanel(): NotificationsPanel {
    panel?.let { return it }
    val newPanel = NotificationsPanel(frameProject, this)
    panel = newPanel
    subscribeToMembers(newPanel)
    return newPanel
  }

  /** Keeps the feed registered while the members of the workspace change. The listener only queues work. */
  private fun subscribeToMembers(panel: NotificationsPanel) {
    workspace.messageBus.connect(this).subscribe(WorkspaceMembersListener.TOPIC, object : WorkspaceMembersListener {
      override fun memberAdded(project: Project) {
        ApplicationManager.getApplication().invokeLater {
          if (!project.isDisposed && registeredProjects.add(project)) {
            ApplicationNotificationsModel.register(project, panel)
          }
        }
      }

      override fun memberRemoved(project: Project) {
        ApplicationManager.getApplication().invokeLater {
          if (registeredProjects.remove(project) && !project.isDisposed) {
            ApplicationNotificationsModel.unregister(project)
          }
        }
      }
    })
  }

  /** The feed joins the notifications of every project of the workspace. */
  private fun registerWorkspaceProjects(panel: NotificationsPanel) {
    registeredProjects.removeIf { it.isDisposed }
    // the model of the frame project holds the application level notifications
    for (p in workspace.projects + frameProject) {
      if (!p.isDisposed && registeredProjects.add(p)) {
        ApplicationNotificationsModel.register(p, panel)
      }
    }
  }

  private fun createPopup(panel: NotificationsPanel): JBPopup {
    val content = JPanel(BorderLayout())
    content.preferredSize = JBUI.size(POPUP_WIDTH, POPUP_HEIGHT)
    content.add(panel.component)

    val gearGroup = panel.createActions()
    gearGroup.templatePresentation.icon = AllIcons.Ide.Notification.Gear
    gearGroup.templatePresentation.isPopupGroup = true

    val toolbar = ActionManager.getInstance().createActionToolbar(ActionPlaces.TOOLBAR, DefaultActionGroup(gearGroup), true)
    toolbar.targetComponent = panel.component
    toolbar.setReservePlaceAutoPopupIcon(false)
    toolbar.component.isOpaque = false

    return JBPopupFactory.getInstance().createComponentPopupBuilder(content, panel.component)
      .setProject(frameProject)
      .setTitle(ActionCenter.toolwindowName)
      .setMovable(true)
      .setResizable(true)
      .setFocusable(true)
      .setRequestFocus(true)
      .setCommandButton(object : ActiveComponent.Adapter() {
        override fun getComponent(): JComponent = toolbar.component
      })
      .addListener(object : JBPopupListener {
        override fun beforeShown(event: LightweightWindowEvent) {
          ApplicationNotificationsModel.fireNotificationsPanelVisible(frameProject)
          panel.updateComponents()
        }

        override fun onClosed(event: LightweightWindowEvent) {
          for (p in registeredProjects) {
            if (!p.isDisposed) {
              ApplicationNotificationsModel.markAllRead(p)
            }
          }
        }
      })
      .createPopup()
  }

  private fun showAboveWidget(popup: JBPopup) {
    val widget = findWidgetComponent()
    if (widget != null && widget.isShowing) {
      val size = if (popup is AbstractPopup) popup.sizeForPositioning else popup.content.preferredSize
      popup.show(RelativePoint(widget, Point(widget.width - size.width, -size.height)))
    }
    else {
      popup.showCenteredInCurrentWindow(frameProject)
    }
  }

  private fun findWidgetComponent(): JComponent? {
    val statusBar = WindowManager.getInstance().getStatusBar(frameProject) ?: return null
    val widget = statusBar.getWidget(IdeNotificationArea.WIDGET_ID) as? CustomStatusBarWidget ?: return null
    return widget.component
  }

  override fun dispose() {
    for (p in registeredProjects) {
      if (!p.isDisposed) {
        ApplicationNotificationsModel.unregister(p)
      }
    }
    registeredProjects.clear()
  }
}
