// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.openapi.Disposable
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManagerListener
import com.intellij.platform.lsp.api.LspCrashPolicy
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.common.FakeLspIntegration
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.impl.LspClientManagerImpl
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

private const val PLANNED_EXIT_CODE = 42
private const val CRASH_EXIT_CODE = 13

/** The tests of [LspCrashPolicy]: the auto-restart after a crash, its budget, and the planned-restart exit codes. */
@TestApplication
class LspCrashPolicyTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  private fun fakeClients(integration: FakeLspIntegration): List<LspClientImpl> =
    LspClientManagerImpl.getInstanceImpl(project).getClients(integration.providerClass).toList()

  private fun runningClients(integration: FakeLspIntegration): List<LspClientImpl> =
    fakeClients(integration).filter { it.state == LspServerState.Initializing || it.state == LspServerState.Running }

  /** Waits until one client of [integration] runs and it is not [previousClient], then returns it. */
  private suspend fun awaitReplacementClient(integration: FakeLspIntegration, previousClient: LspClientImpl): LspClientImpl {
    waitUntilAssertSucceeds(message = "A replacement LSP client should start") {
      val running = fakeClients(integration).filter { it.state == LspServerState.Running }
      assertEquals(1, running.size)
      assertNotSame(previousClient, running.single())
    }
    return integration.client
  }

  @Nested
  inner class PlannedRestart {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      crashPolicy = LspCrashPolicy(maxRestarts = 0, restartExitCodes = setOf(PLANNED_EXIT_CODE), restartDelayMs = 10),
    )

    @Test
    fun `a planned exit code restarts the server and spends no crash budget`(): Unit = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("planned.txt", "text").virtualFile
      val session1 = fakeLspIntegration.serverSession(virtualFile)
      val client1 = fakeLspIntegration.client

      session1.terminateProcess(PLANNED_EXIT_CODE)

      val client2 = awaitReplacementClient(fakeLspIntegration, client1)
      // the terminated client left the list, so the widget shows no stale 'Terminated' entry next to the new client
      assertEquals(listOf(client2), fakeClients(integration = fakeLspIntegration))
      // the new client opens the file again
      val session2 = fakeLspIntegration.serverSession(virtualFile)
      assertEquals(session2.fileUri(virtualFile), session1.fileUri(virtualFile))
    }

    @Test
    fun `an exit code outside the planned set does not restart with an exhausted budget`(): Unit = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("unplanned.txt", "text").virtualFile
      val session = fakeLspIntegration.serverSession(virtualFile)
      val client = fakeLspIntegration.client

      session.terminateProcess(CRASH_EXIT_CODE)

      waitUntilAssertSucceeds(message = "The client should become terminated") {
        assertEquals(LspServerState.ShutdownUnexpectedly, client.state)
      }
      // the restart delay is 10 ms, so a wrongly scheduled restart would have started a client by now
      delay(500)
      assertEquals(emptyList<LspClientImpl>(), runningClients(fakeLspIntegration))
      assertEquals(listOf(client), fakeClients(fakeLspIntegration))
    }
  }

  @Nested
  inner class ExplicitStop {
    private val starts = Channel<Unit>(Channel.UNLIMITED)
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      beforeServerStart = { starts.trySend(Unit) },
      crashPolicy = LspCrashPolicy(restartDelayMs = 10),
    )

    @Test
    fun `an explicit stop does not restart the server when the process exits`(): Unit = timeoutRunBlocking {
      val file = codeInsightFixture.configureByText("stop.txt", "text").virtualFile
      fakeLspIntegration.serverSession(file)
      starts.receive()

      LspClientManagerImpl.getInstanceImpl(project).stopClients(fakeLspIntegration.providerClass)

      // A restart after the process exits would start another server after 10 ms.
      assertNull(withTimeoutOrNull(1_000) { starts.receive() })
      assertEquals(emptyList<LspClientImpl>(), fakeClients(fakeLspIntegration))
    }
  }

  @Nested
  inner class CrashBudget {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      crashPolicy = LspCrashPolicy(maxRestarts = 1, windowMs = 60_000, restartDelayMs = 10),
    )

    @Test
    fun `a crash restarts the server until the budget of the window is spent`(
      @TestDisposable disposable: Disposable,
    ): Unit = timeoutRunBlocking {
      val exhausted = Channel<LspClient>(Channel.UNLIMITED)
      LspClientManagerImpl.getInstanceImpl(project).addListener(object : LspClientManagerListener {
        override fun serverRestartLimitReached(lspClient: LspClient) {
          exhausted.trySend(lspClient)
        }
      }, disposable)
      val virtualFile = codeInsightFixture.configureByText("crash.txt", "text").virtualFile
      val session1 = fakeLspIntegration.serverSession(virtualFile)
      val client1 = fakeLspIntegration.client

      session1.terminateProcess(CRASH_EXIT_CODE)
      val client2 = awaitReplacementClient(fakeLspIntegration, client1)

      val session2 = fakeLspIntegration.serverSession(virtualFile)
      session2.terminateProcess(CRASH_EXIT_CODE)

      assertSame(client2, exhausted.receive())
      waitUntilAssertSucceeds(message = "The second crash within the window should leave the client terminated") {
        assertEquals(LspServerState.ShutdownUnexpectedly, client2.state)
      }
      // the restart delay is 10 ms, so a wrongly scheduled restart would have started a client by now
      delay(500)
      assertEquals(emptyList<LspClientImpl>(), runningClients(fakeLspIntegration))
      assertSame(client2, fakeClients(fakeLspIntegration).single())
    }
  }

  @Nested
  inner class DefaultPolicy {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `without a policy a crashed server stays terminated`(): Unit = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("never.txt", "text").virtualFile
      val session = fakeLspIntegration.serverSession(virtualFile)
      val client = fakeLspIntegration.client

      session.terminateProcess(CRASH_EXIT_CODE)

      waitUntilAssertSucceeds(message = "The client should become terminated") {
        assertEquals(LspServerState.ShutdownUnexpectedly, client.state)
      }
      delay(500)
      assertEquals(emptyList<LspClientImpl>(), runningClients(fakeLspIntegration))
    }
  }
}
