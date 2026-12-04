package com.intellij.platform.lsp

import com.intellij.idea.TestFor
import com.intellij.notification.Notification
import com.intellij.openapi.application.EDT
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.awaitNotification
import com.intellij.platform.lsp.common.collectNotifications
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.common.stopFakeServers
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestFor(issues = ["IJPL-262794"])
internal class LspShowMessageRequestTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val project by projectFixture
  }

  private val codeInsightFixture by codeInsightModuleFixture(projectFixture)

  private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

  @Test
  fun `a clicked button answers its option and expires the notification`() = timeoutRunBlocking {
    collectNotifications(project) { notifications ->
      val serverSession = startServer()
      val answer = showMessageRequest(serverSession, "click-marker", listOf(MessageActionItem("Yes"), MessageActionItem("No")))
      val notification = awaitNotification(notifications, "click-marker")
      val noAction = notification.actions.single { it.templatePresentation.text == "No" }

      withContext(Dispatchers.EDT) {
        Notification.fire(notification, noAction, null)
      }

      assertEquals("No", answer.await()?.title, "The client should answer the option of the clicked button")
      assertTrue(notification.isExpired, "The answer should expire the notification")
      stopFakeServers(project, fakeLspIntegration.providerClass)
    }
  }

  @Test
  fun `an expired notification answers null`() = timeoutRunBlocking {
    collectNotifications(project) { notifications ->
      val serverSession = startServer()
      val answer = showMessageRequest(serverSession, "expiry-marker", listOf(MessageActionItem("Yes")))

      awaitNotification(notifications, "expiry-marker").expire()

      assertNull(answer.await(), "The expiry of the notification should answer null")
      stopFakeServers(project, fakeLspIntegration.providerClass)
    }
  }

  @Test
  fun `a request with null actions answers null when its notification expires`() = timeoutRunBlocking {
    collectNotifications(project) { notifications ->
      val serverSession = startServer()
      val answer = showMessageRequest(serverSession, "null-actions-marker", null)

      awaitNotification(notifications, "null-actions-marker").expire()

      assertNull(answer.await(), "The expiry of the notification should answer null")
      stopFakeServers(project, fakeLspIntegration.providerClass)
    }
  }

  @Test
  fun `a request with an empty list of actions answers null when its notification expires`() = timeoutRunBlocking {
    collectNotifications(project) { notifications ->
      val serverSession = startServer()
      val answer = showMessageRequest(serverSession, "empty-actions-marker", emptyList())

      awaitNotification(notifications, "empty-actions-marker").expire()

      assertNull(answer.await(), "The expiry of the notification should answer null")
      stopFakeServers(project, fakeLspIntegration.providerClass)
    }
  }

  @Test
  fun `a server cancel expires the notification`() = timeoutRunBlocking {
    collectNotifications(project) { notifications ->
      val serverSession = startServer()
      val answer = showMessageRequest(serverSession, "cancel-marker", listOf(MessageActionItem("Yes")))
      val notification = awaitNotification(notifications, "cancel-marker")

      // The cancel of the coroutine cancels the request future of the server. Then lsp4j sends `$/cancelRequest`.
      answer.cancel()

      waitUntil("The server cancel should expire the notification") { notification.isExpired }
      stopFakeServers(project, fakeLspIntegration.providerClass)
    }
  }

  @Test
  fun `a client stop expires the notification and sends no response`() = timeoutRunBlocking {
    collectNotifications(project) { notifications ->
      val serverSession = startServer()
      val answer = showMessageRequest(serverSession, "stop-marker", listOf(MessageActionItem("Yes")))
      val notification = awaitNotification(notifications, "stop-marker")

      stopFakeServers(project, fakeLspIntegration.providerClass)

      assertTrue(notification.isExpired, "The client stop should expire the notification")
      // The client releases the requests, and then waits for the answer to `shutdown`.
      // The server reads the messages in order, so a response to the request would complete the answer first.
      assertFalse(answer.isCompleted, "The client should send no response after the stop")
      answer.cancel()
    }
  }

  private suspend fun startServer(): FakeLspServerSession =
    fakeLspIntegration.serverSession(codeInsightFixture.configureByText("test.txt", "hello world").virtualFile)

  /**
   * The server sends a `window/showMessageRequest` request with [marker] as the message.
   * The answer completes on the message thread of the server, before the server reads the next message.
   */
  private fun CoroutineScope.showMessageRequest(
    serverSession: FakeLspServerSession,
    marker: String,
    actions: List<MessageActionItem>?,
  ): Deferred<MessageActionItem?> = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
    serverSession.sendRequest(serverSession.SHOW_MESSAGE_REQUEST) {
      ShowMessageRequestParams(actions).apply {
        type = MessageType.Info
        message = marker
      }
    }
  }
}
