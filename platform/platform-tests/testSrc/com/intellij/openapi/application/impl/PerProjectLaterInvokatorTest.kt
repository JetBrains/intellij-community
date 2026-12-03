// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ModalityStateListener
import com.intellij.openapi.application.impl.LaterInvocator.enterModal
import com.intellij.openapi.application.impl.LaterInvocator.invokeLater
import com.intellij.openapi.application.impl.LaterInvocator.leaveModal
import com.intellij.openapi.util.Conditions
import com.intellij.testFramework.SkipInHeadlessEnvironment
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.awt.Dialog
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

private class NumberedRunnable (private val myNumber: Int, private val myConsumer: (Int) -> Unit = {}) : Runnable {
  override fun run() = myConsumer.invoke(myNumber)
}

@SkipInHeadlessEnvironment
@TestApplication
class RunnableActionsTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  // a real java.awt.Window cannot be instantiated in a headless environment, and doing that in a field initializer
  // breaks the very discovery of this class (before @SkipInHeadlessEnvironment has a chance to skip it), so the dialogs are created lazily
  private val myPerProjectModalDialog by lazy { Dialog(null, "Per-project modal dialog", Dialog.ModalityType.DOCUMENT_MODAL) }
  private val myApplicationModalDialog by lazy { Dialog(null, "Owned dialog", Dialog.ModalityType.DOCUMENT_MODAL) }

  @Test
  fun testModalityStateChangedListener(): Unit = timeoutRunBlocking(2.minutes, context = Dispatchers.EDT) {
    LaterInvocator.addModalityStateListener(createModalityStateListener(), testRootDisposable)

    assertModalityStateNotifications()
  }

  @Test
  fun testModalityStateChangedTopicListener(): Unit = timeoutRunBlocking(2.minutes, context = Dispatchers.EDT) {
    ApplicationManager.getApplication().messageBus.connect(testRootDisposable).subscribe(ModalityStateListener.TOPIC, createModalityStateListener())

    assertModalityStateNotifications()
  }

  private fun createModalityStateListener(): ModalityStateListener {
    val enteringOrder = booleanArrayOf(true, true, false, false)
    val enteringIndex = AtomicInteger(-1)

    return object : ModalityStateListener {
      override fun beforeModalityStateChanged(entering: Boolean, modalEntity: Any) {
        if (entering != enteringOrder[enteringIndex.incrementAndGet()]) {
          throw RuntimeException(
            "Entrance index: " + enteringIndex + "; value: " + entering + " expected value: " + enteringOrder[enteringIndex.get()])
        }
      }
    }
  }

  private fun assertModalityStateNotifications() {
    ThreadingAssertions.assertEventDispatchThread()
    val project = projectFixture.get()
    assertTrue(
    Testable()
      .suspendEDT()
      .execute { invokeLater(ModalityState.nonModal(), Conditions.alwaysFalse<Any>(), NumberedRunnable(1)) }
      .flushEDT()
      .execute { enterModal(myApplicationModalDialog) }
      .flushEDT()
      .execute { invokeLater(ModalityState.current(), Conditions.alwaysFalse<Any>(), NumberedRunnable(2)) }
      .flushEDT()
      .execute { enterModal(project, myPerProjectModalDialog) }
      .flushEDT()
      .execute { invokeLater(ModalityState.nonModal(), Conditions.alwaysFalse<Any>(), NumberedRunnable(3)) }
      .flushEDT()
      .execute { invokeLater(ModalityState.current(), Conditions.alwaysFalse<Any>(), NumberedRunnable(4)) }
      .flushEDT()
      .execute { leaveModal(project, myPerProjectModalDialog) }
      .flushEDT()
      .execute { invokeLater(ModalityState.nonModal(), Conditions.alwaysFalse<Any>(), NumberedRunnable(5)) }
      .flushEDT()
      .execute { leaveModal(myApplicationModalDialog) }
      .flushEDT()
      .continueEDT()
      .ifExceptions { exception -> fail(exception.toString()) }
      .completed()
      .waitCompletion(100_000))
  }
}
