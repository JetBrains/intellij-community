// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.ide.DataManager
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.util.Disposer
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.panel
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.PropertyKey
import javax.swing.JButton
import javax.swing.JComponent

/**
 * The platform registers this notification group for tests and internal actions. It is hidden from the settings.
 */
private const val GROUP_ID: @NonNls String = "Test Notification"

internal class NotificationPanel : UISandboxPanel {

  override val title: String = "Notification"

  override fun createContent(disposable: Disposable): JComponent {
    val notifications = mutableSetOf<Notification>()
    val hint = ShownHint()
    Disposer.register(disposable) {
      notifications.toList().forEach(Notification::expire)
    }

    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.notification.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.variants")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.notification.default.note"))
        }
        sample(hint, "sandbox.notification.label.information", notifications) {
          create("sandbox.notification.information.title", "sandbox.notification.information.content", NotificationType.INFORMATION)
        }
        sample(hint, "sandbox.notification.label.warning", notifications) {
          create("sandbox.notification.warning.title", "sandbox.notification.warning.content", NotificationType.WARNING)
        }
        sample(hint, "sandbox.notification.label.error", notifications) {
          create("sandbox.notification.error.title", "sandbox.notification.error.content", NotificationType.ERROR)
        }
        sample(hint, "sandbox.notification.label.actions", notifications) {
          create("sandbox.notification.actions.title", "sandbox.notification.actions.content", NotificationType.INFORMATION)
            .addActions("sandbox.notification.action.sample", "sandbox.notification.action.not.now")
        }
        sample(hint, "sandbox.notification.label.suggestion", notifications) {
          create("sandbox.notification.suggestion.title", "sandbox.notification.suggestion.content", NotificationType.INFORMATION)
            .setSuggestionType(true)
            .addActions("sandbox.notification.action.sample", "sandbox.notification.action.not.now")
        }
      }
    }
  }

  private fun Panel.sample(hint: ShownHint,
                           @PropertyKey(resourceBundle = "messages.DevkitUiDslBundle") labelKey: String,
                           notifications: MutableSet<Notification>,
                           create: () -> Notification) {
    row(DevkitUiDslBundle.message(labelKey)) {
      val button = cell(JButton(DevkitUiDslBundle.message("sandbox.notification.button"))).component
      val rowHint = comment(DevkitUiDslBundle.message("sandbox.notification.hint")).visible(false)
      button.addActionListener {
        val notification = create()
        notifications.add(notification)
        notification.whenExpired { notifications.remove(notification) }
        notification.notify(CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(button)))
        hint.show(rowHint)
      }
    }
  }

  private fun create(@PropertyKey(resourceBundle = "messages.DevkitUiDslBundle") titleKey: String,
                     @PropertyKey(resourceBundle = "messages.DevkitUiDslBundle") contentKey: String,
                     type: NotificationType): Notification {
    return Notification(GROUP_ID, DevkitUiDslBundle.message(titleKey), DevkitUiDslBundle.message(contentKey), type)
  }

  private fun Notification.addActions(@PropertyKey(resourceBundle = "messages.DevkitUiDslBundle") vararg keys: String): Notification {
    for (key in keys) {
      addAction(NotificationAction.createSimpleExpiring(DevkitUiDslBundle.message(key)) {})
    }
    return this
  }
}

/**
 * Shows the hint next to the button of the last shown notification, and hides the previous hint.
 */
private class ShownHint {
  private var current: Cell<*>? = null

  fun show(hint: Cell<*>) {
    current?.visible(false)
    hint.visible(true)
    current = hint
  }
}
