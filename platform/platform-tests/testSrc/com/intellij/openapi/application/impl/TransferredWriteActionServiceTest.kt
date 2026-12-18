// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.TransferredWriteActionListener
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.concurrency.TransferredWriteActionService
import com.intellij.util.ui.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Collections

@TestApplication
internal class TransferredWriteActionServiceTest {

  @Test
  fun `isInTransferredWriteAction reports true only inside transferred write action on EDT`() {
    val service = ApplicationManager.getApplication().service<TransferredWriteActionService>()
    assertFalse(service.isInTransferredWriteAction())

    var inNormalWriteAction = true
    ApplicationManager.getApplication().invokeAndWait {
      runWriteAction {
        inNormalWriteAction = service.isInTransferredWriteAction()
      }
    }
    assertFalse(inNormalWriteAction)

    var inBackgroundWriteAction = true
    var inTransferredWriteAction = false
    var afterTransferredWriteAction = true
    runBlocking(Dispatchers.Default) {
      backgroundWriteAction {
        inBackgroundWriteAction = service.isInTransferredWriteAction()
        service.runOnEdtWithTransferredWriteActionAndWait {
          inTransferredWriteAction = service.isInTransferredWriteAction()
        }
        afterTransferredWriteAction = service.isInTransferredWriteAction()
      }
    }

    assertFalse(inBackgroundWriteAction)
    assertTrue(inTransferredWriteAction)
    assertFalse(afterTransferredWriteAction)
  }

  @Test
  fun `TransferredWriteActionListener propagates state in LIFO order for transfers to EDT`(@TestDisposable disposable: Disposable) {
    val app = ApplicationManagerEx.getApplicationEx()
    val service = app.service<TransferredWriteActionService>()
    val events = Collections.synchronizedList(mutableListOf<String>())
    val localDisposable = Disposer.newDisposable(disposable, "transfer-listener-test")

    app.addTransferredWriteActionListener(object : TransferredWriteActionListener<String> {
      override fun beforeWriteActionTransferred(): String {
        assertTrue(app.isWriteAccessAllowed)
        val from = if (EDT.isCurrentThreadEdt()) "edt" else "bgt"
        events.add("L1:before:$from")
        return "L1-$from"
      }

      override fun transferredWriteActionStarted(state: String) {
        assertTrue(app.isWriteAccessAllowed)
        val on = if (EDT.isCurrentThreadEdt()) "edt" else "bgt"
        events.add("L1:start:$on:$state")
      }

      override fun transferredWriteActionFinished(state: String) {
        assertTrue(app.isWriteAccessAllowed)
        val on = if (EDT.isCurrentThreadEdt()) "edt" else "bgt"
        events.add("L1:finish:$on:$state")
      }
    }, localDisposable)

    app.addTransferredWriteActionListener(object : TransferredWriteActionListener<String> {
      override fun beforeWriteActionTransferred(): String {
        val from = if (EDT.isCurrentThreadEdt()) "edt" else "bgt"
        events.add("L2:before:$from")
        return "L2-$from"
      }

      override fun transferredWriteActionStarted(state: String) {
        val on = if (EDT.isCurrentThreadEdt()) "edt" else "bgt"
        events.add("L2:start:$on:$state")
      }

      override fun transferredWriteActionFinished(state: String) {
        val on = if (EDT.isCurrentThreadEdt()) "edt" else "bgt"
        events.add("L2:finish:$on:$state")
      }
    }, localDisposable)

    runBlocking(Dispatchers.Default) {
      backgroundWriteAction {
        service.runOnEdtWithTransferredWriteActionAndWait {
          events.add("action:edt")
          service.runOnBackgroundThreadWithTransferredWriteActionAndWait {
            events.add("action:bgt")
          }
        }
      }
    }

    assertEquals(
      listOf(
        "L1:before:bgt",
        "L2:before:bgt",
        "L1:start:edt:L1-bgt",
        "L2:start:edt:L2-bgt",
        "action:edt",
        "action:bgt",
        "L2:finish:edt:L2-bgt",
        "L1:finish:edt:L1-bgt",
      ),
      events,
    )

    events.clear()
    Disposer.dispose(localDisposable)
    runBlocking(Dispatchers.Default) {
      backgroundWriteAction {
        service.runOnEdtWithTransferredWriteActionAndWait {
          events.add("action:after-dispose")
        }
      }
    }
    assertEquals(listOf("action:after-dispose"), events)
  }

  @Test
  fun `failing TransferredWriteActionListener does not break other listeners`(@TestDisposable disposable: Disposable) {
    val app = ApplicationManagerEx.getApplicationEx()
    val service = app.service<TransferredWriteActionService>()
    val events = Collections.synchronizedList(mutableListOf<String>())

    app.addTransferredWriteActionListener(object : TransferredWriteActionListener<Unit> {
      override fun beforeWriteActionTransferred() {
        events.add("failBefore:before")
        throw RuntimeException("capture failed")
      }

      override fun transferredWriteActionStarted(state: Unit) {
        events.add("failBefore:start")
      }

      override fun transferredWriteActionFinished(state: Unit) {
        events.add("failBefore:finish")
      }
    }, disposable)

    app.addTransferredWriteActionListener(object : TransferredWriteActionListener<Unit> {
      override fun beforeWriteActionTransferred() {
        events.add("failStart:before")
      }

      override fun transferredWriteActionStarted(state: Unit) {
        events.add("failStart:start")
        throw RuntimeException("start failed")
      }

      override fun transferredWriteActionFinished(state: Unit) {
        events.add("failStart:finish")
      }
    }, disposable)

    app.addTransferredWriteActionListener(object : TransferredWriteActionListener<String> {
      override fun beforeWriteActionTransferred(): String {
        events.add("ok:before")
        return "ok-state"
      }

      override fun transferredWriteActionStarted(state: String) {
        events.add("ok:start:$state")
      }

      override fun transferredWriteActionFinished(state: String) {
        events.add("ok:finish:$state")
      }
    }, disposable)

    val errors = Collections.synchronizedList(mutableListOf<Throwable>())
    LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        if (t != null) {
          errors.add(t)
        }
        return Action.NONE
      }
    }) {
      runBlocking(Dispatchers.Default) {
        backgroundWriteAction {
          service.runOnEdtWithTransferredWriteActionAndWait {
            events.add("action")
          }
        }
      }
    }

    assertEquals(listOf("capture failed", "start failed"), errors.map { it.message })
    assertEquals(
      listOf(
        "failBefore:before",
        "failStart:before",
        "ok:before",
        "failStart:start",
        "ok:start:ok-state",
        "action",
        "ok:finish:ok-state",
      ),
      events,
    )
  }
}
