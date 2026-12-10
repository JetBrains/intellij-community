// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.notification

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.notification.impl.NotificationsConfigurationImpl
import com.intellij.notification.impl.ui.NotificationsUtil
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.useProjectAsync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * @author Alexander Lobas
 */
@TestApplication
class NotificationTest {
  @Test
  fun testMessages() {
    assertEquals("Title (Subtitle): Content", buildStatusMessage("Title", "Subtitle", "Content"))

    assertEquals("Title: Hello world<<>><>", buildStatusMessage("Title", "Hello&nbsp;world&laquo;&raquo;&lt;&gt;"))

    assertEquals("Title: first line second line third // Action",
                 buildStatusMessage("Title",
                                    "<html><body> " +
                                    "<font size=\"3\">first line<br>" +
                                    "second line<br>" +
                                    "third<br>" +
                                    "<a href=\"create\">Action</a><br>" +
                                    "</body></html>"))

    assertEquals("Title: message", buildStatusMessage("Title", "<p>message</p>"))

    assertEquals("title: foo bar", buildStatusMessage("title", "foo<br/>bar"))

    assertEquals("title: foo bar", buildStatusMessage("title", "foo\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\nbar"))

    assertEquals("Title: Content // Action1 // Action2 // Action3", buildStatusMessage("Title", null, "Content", "Action1", "Action2", "Action3"))
  }

  private fun buildStatusMessage(title: String, content: String): String {
    return buildStatusMessage(title, null, content)
  }

  private fun buildStatusMessage(title: String, subtitle: String?, content: String, vararg actions: String): String {
    val notification = Notification("IDE-errors", title, content, NotificationType.ERROR)
    if (subtitle != null) {
      notification.subtitle = subtitle
    }
    for (action in actions) {
      notification.addAction(object : AnAction(action) {
        override fun actionPerformed(e: AnActionEvent) {
        }
      })
    }
    return NotificationsUtil.buildStatusMessage(notification)
  }

  @Test
  fun testNotificationLocationConfiguration() {
    val configuration = NotificationsConfigurationImpl()
    assertEquals(NotificationLocation.getDefaultLocation(), configuration.notificationLocation)
    assertNull(configuration.state!!.getAttributeValue("notificationLocation"))

    for (location in NotificationLocation.entries) {
      configuration.notificationLocation = location
      val state = configuration.state!!
      assertEquals(location.stringValue, state.getAttributeValue("notificationLocation"))

      val newConfiguration = NotificationsConfigurationImpl()
      newConfiguration.loadState(state)
      assertEquals(location, newConfiguration.notificationLocation)
    }
  }

  @Test
  fun testNotificationLocationFlags() {
    assertTrue(NotificationLocation.TOP_LEFT.isTop)
    assertTrue(NotificationLocation.TOP_LEFT.isLeft)
    assertTrue(NotificationLocation.TOP_RIGHT.isTop)
    assertFalse(NotificationLocation.TOP_RIGHT.isLeft)
    assertFalse(NotificationLocation.BOTTOM_LEFT.isTop)
    assertTrue(NotificationLocation.BOTTOM_LEFT.isLeft)
    assertFalse(NotificationLocation.BOTTOM_RIGHT.isTop)
    assertFalse(NotificationLocation.BOTTOM_RIGHT.isLeft)
  }

  @Test
  fun testNotificationExpiresWhenProjectClosesDuringDelivery(@TempDir projectDir: Path): Unit = timeoutRunBlocking {
    val projectManager = ProjectManagerEx.getInstanceEx()
    val project = projectManager.newProjectAsync(projectDir, OpenProjectTask {
      isNewProject = true
      runConfigurators = false
      projectName = "notification-disposal"
    })
    project.useProjectAsync {
      val notification = Notification("IDE-errors", "Title", "Content", NotificationType.ERROR)
      project.messageBus.connect().subscribe(Notifications.TOPIC, object : Notifications {
        override fun notify(notification: Notification) {
          assertFalse(project.isDisposed)
          assertTrue(projectManager.forceCloseProject(project, save = false))
        }
      })
      try {
        withContext(Dispatchers.EDT) {
          writeIntentReadAction {
            notification.notify(project)
          }
        }
        assertTrue(project.isDisposed)
      }
      finally {
        notification.expire()
      }
    }
  }
}
