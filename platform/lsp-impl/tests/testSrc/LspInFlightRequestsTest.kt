// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.platform.lsp.common.UnansweredRequest
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.features.documentation.TextRangeAndMarkupContent
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.MarkupKind
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * The tests of [com.intellij.platform.lsp.impl.LspInFlightRequests]: the callers that ask the server for the same
 * thing share one request, a cancelled caller leaves the request running, and a wait with read access yields to a
 * pending write action.
 *
 * No test helper drives a feature under a controlled progress indicator or a non-cancellable read action,
 * so the tests call the request executor the way the documentation feature does.
 */
@TestApplication
internal class LspInFlightRequestsTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
    configureServerCapabilities = {
      hoverProvider = Either.forLeft(true)
    },
  )

  private val hoverAnswer = Hover(MarkupContent(MarkupKind.MARKDOWN, "docs"))

  @Test
  fun `a cancelled caller leaves the request running and its rerun awaits the same request`(): Unit = timeoutRunBlocking {
    val virtualFile = codeInsightFixture.configureByText("shared.txt", "text").virtualFile
    val session = fakeLspIntegration.serverSession(virtualFile)
    val client = fakeLspIntegration.client

    val requestArrived = CompletableDeferred<Unit>()
    val releaseAnswer = CompletableDeferred<Unit>()
    // one expectation: a second hover request would be unmatched and fail the test on the fixture teardown
    session.expectRequest(session.HOVER) {
      requestArrived.complete(Unit)
      releaseAnswer.await()
      hoverAnswer
    }

    val indicator = EmptyProgressIndicator()
    val cancelledCaller = async(Dispatchers.Default) {
      try {
        ProgressManager.getInstance().runProcess(
          { runReadAction { client.requestExecutor.getHoverCaching(virtualFile, offset = 1) } }, indicator)
        false
      }
      catch (_: ProcessCanceledException) {
        true
      }
    }
    requestArrived.await()
    indicator.cancel()
    assertTrue(cancelledCaller.await(), "The cancelled caller should end its wait with a ProcessCanceledException")

    val rerunThread = AtomicReference<Thread>()
    val rerunCaller = async(Dispatchers.Default) {
      rerunThread.set(Thread.currentThread())
      runReadAction { client.requestExecutor.getHoverCaching(virtualFile, offset = 1) }
    }
    // release the answer only when the rerun awaits the shared request: a completed request leaves the registry,
    // and a rerun that comes after that asks the server again by design
    waitUntilAssertSucceeds(message = "The rerun should await the shared request") {
      val thread = rerunThread.get()
      assertNotNull(thread)
      assertTrue(thread.stackTrace.any { it.methodName == "awaitShared" })
    }
    releaseAnswer.complete(Unit)
    assertNotNull(rerunCaller.await(), "The rerun should get the answer of the shared request")
    assertEquals(1, session.receivedRequests(session.HOVER).size)
  }

  @Test
  fun `a new document version replaces the shared request`(): Unit = timeoutRunBlocking {
    val virtualFile = codeInsightFixture.configureByText("restamped.txt", "text").virtualFile
    val session = fakeLspIntegration.serverSession(virtualFile)
    val client = fakeLspIntegration.client

    val firstRequestArrived = CompletableDeferred<Unit>()
    val firstRequest = UnansweredRequest()
    session.expectRequest(session.HOVER) {
      firstRequestArrived.complete(Unit)
      firstRequest.hold()
    }

    val indicator = EmptyProgressIndicator()
    val cancelledCaller = async(Dispatchers.Default) {
      try {
        ProgressManager.getInstance().runProcess(
          { runReadAction { client.requestExecutor.getHoverCaching(virtualFile, offset = 1) } }, indicator)
        false
      }
      catch (_: ProcessCanceledException) {
        true
      }
    }
    firstRequestArrived.await()
    indicator.cancel()
    assertTrue(cancelledCaller.await())

    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(fakeLspIntegration.client.project) {
        codeInsightFixture.editor.document.insertString(0, "x")
      }
    }
    session.expectRequest(session.HOVER) { hoverAnswer }

    val rerunCaller = async(Dispatchers.Default) {
      runReadAction { client.requestExecutor.getHoverCaching(virtualFile, offset = 1) }
    }
    assertNotNull(rerunCaller.await(), "The caller with the new document version should get a fresh answer")
    waitUntilAssertSucceeds(message = "The request of the old document version should be cancelled") {
      assertTrue(firstRequest.isCancelled)
    }
    assertEquals(2, session.receivedRequests(session.HOVER).size)
  }

  @Test
  fun `a wait under a non-cancellable read action yields to a pending write action`(): Unit = timeoutRunBlocking {
    val virtualFile = codeInsightFixture.configureByText("yield.txt", "text").virtualFile
    val session = fakeLspIntegration.serverSession(virtualFile)
    val client = fakeLspIntegration.client

    val requestArrived = CompletableDeferred<Unit>()
    val heldRequest = session.expectRequest(session.HOVER) {
      requestArrived.complete(Unit)
      UnansweredRequest().hold()
    }

    val caller = async(Dispatchers.Default) {
      // without the yield, this non-cancellable read holds the write action below for the whole minute, and the test times out
      ReadAction.compute<TextRangeAndMarkupContent?, Throwable> {
        client.requestExecutor.getHoverCaching(virtualFile, offset = 1, timeoutMs = 60_000)
      }
    }
    requestArrived.await()
    edtWriteAction { }
    assertNull(caller.await(), "The yielded wait should answer like a wait that timed out")
    heldRequest.cancel()
  }
}
