// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.useBackgroundWriteAction
import com.intellij.openapi.components.service
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.application
import com.intellij.util.concurrency.TransferredWriteActionService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@TestApplication
class PsiLockTest {
  private companion object {
    val WAIT_TIMEOUT: Duration = 5.seconds
  }

  @Test
  fun `the application installs the urgent events dispatcher`() {
    assertThat(PsiLock.getUrgentEventsDispatcher()).isNotNull
  }

  @Test
  fun `a background thread blocks until the lock is free`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val psiLock = PsiLock()
    val lock = psiLock.lockForTests
    val dispatchCount = AtomicInteger()
    withUrgentEventsDispatcher({ dispatchCount.incrementAndGet() }) {
      val waiterAcquired = AtomicBoolean()
      val holder = launch(Dispatchers.IO) {
        psiLock.lock().use {
          val waiter = launch(Dispatchers.IO) {
            psiLock.lock().use {
              waiterAcquired.set(lock.isHeldByCurrentThread)
            }
          }
          waitUntil { lock.hasQueuedThreads() }
          assertThat(waiter.isCompleted).isFalse
        }
      }
      holder.join()
      assertThat(waiterAcquired.get()).isTrue
      assertThat(dispatchCount.get()).isZero
    }
  }

  @Test
  fun `EDT acquires a free lock without dispatch`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val psiLock = PsiLock()
    val lock = psiLock.lockForTests
    val dispatchCount = AtomicInteger()
    withUrgentEventsDispatcher({ dispatchCount.incrementAndGet() }) {
      withContext(Dispatchers.EDT) {
        psiLock.lock().use {
          assertThat(lock.isHeldByCurrentThread).isTrue
          psiLock.lock().use {
            assertThat(lock.holdCount).isEqualTo(2)
          }
          assertThat(lock.holdCount).isEqualTo(1)
        }
      }
      assertThat(lock.isLocked).isFalse
      assertThat(dispatchCount.get()).isZero
    }
  }

  @Test
  fun `EDT dispatches urgent events while it waits for the lock`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val psiLock = PsiLock()
    val lock = psiLock.lockForTests
    val dispatchCount = AtomicInteger()
    val dispatchOutsideEdt = AtomicBoolean()
    val dispatcher = Runnable {
      if (!SwingUtilities.isEventDispatchThread()) {
        dispatchOutsideEdt.set(true)
      }
      dispatchCount.incrementAndGet()
    }
    withUrgentEventsDispatcher(dispatcher) {
      val lockHeld = CompletableDeferred<Unit>()
      val holder = launch(Dispatchers.IO) {
        psiLock.lock().use {
          lockHeld.complete(Unit)
          // the lock stays held until EDT dispatches urgent events several times
          waitUntil { dispatchCount.get() >= 3 }
        }
      }
      lockHeld.await()
      withContext(Dispatchers.EDT) {
        psiLock.lock().use {
          assertThat(lock.isHeldByCurrentThread).isTrue
        }
      }
      holder.join()
      assertThat(dispatchCount.get()).isGreaterThanOrEqualTo(3)
      assertThat(dispatchOutsideEdt.get()).isFalse
    }
  }

  @Test
  fun `EDT keeps the interrupted status while it waits for the lock`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val psiLock = PsiLock()
    val dispatchCount = AtomicInteger()
    val edtThread = AtomicReference<Thread>()
    withUrgentEventsDispatcher({
      edtThread.compareAndSet(null, Thread.currentThread())
      dispatchCount.incrementAndGet()
    }) {
      val lockHeld = CompletableDeferred<Unit>()
      val holder = launch(Dispatchers.IO) {
        psiLock.lock().use {
          lockHeld.complete(Unit)
          waitUntil { dispatchCount.get() >= 1 }
          edtThread.get().interrupt()
          // EDT continues to wait after the interruption
          val countAfterInterrupt = dispatchCount.get()
          waitUntil { dispatchCount.get() >= countAfterInterrupt + 3 }
        }
      }
      lockHeld.await()
      val interrupted = withContext(Dispatchers.EDT) {
        psiLock.lock().use {
          Thread.interrupted()
        }
      }
      holder.join()
      assertThat(interrupted).isTrue
    }
  }

  /**
   * The holder of the PSI lock runs a background write action and transfers it to EDT.
   * EDT waits for the same PSI lock, so a blocking acquisition on EDT deadlocks.
   * EDT must not hold the write-intent lock, because the background write action excludes it.
   * So the test enters EDT with [Dispatchers.UI].
   *
   * ```
   * background: backgroundWriteAction { psiLock { runOnEdtWithTransferredWriteActionAndWait { } } }
   * EDT: psiLock.lock()      // runs the transferred write action while it waits
   * ```
   */
  @Test
  fun `EDT runs a transferred write action while it waits for the lock`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    Assumptions.assumeTrue(useBackgroundWriteAction)
    val psiLock = PsiLock()
    val lock = psiLock.lockForTests
    val lockHeld = CompletableDeferred<Unit>()
    val transferredActionRanOnEdt = AtomicBoolean()
    val holder = launch {
      backgroundWriteAction {
        psiLock.lock().use {
          lockHeld.complete(Unit)
          waitUntil { lock.hasQueuedThreads() }
          application.service<TransferredWriteActionService>().runOnEdtWithTransferredWriteActionAndWait {
            transferredActionRanOnEdt.set(SwingUtilities.isEventDispatchThread())
          }
        }
      }
    }
    lockHeld.await()
    withContext(Dispatchers.UI) {
      psiLock.lock().close()
    }
    holder.join()
    assertThat(transferredActionRanOnEdt.get()).isTrue
  }

  /**
   * Waits on the current thread until [condition] is true.
   * Fails after [WAIT_TIMEOUT], so that a deadlock fails the test and does not hang it.
   * The wait ignores coroutine cancellation, because it runs inside a lock.
   */
  private fun waitUntil(condition: () -> Boolean) {
    val deadline = System.nanoTime() + WAIT_TIMEOUT.inWholeNanoseconds
    while (!condition()) {
      check(System.nanoTime() < deadline) { "The condition is false after $WAIT_TIMEOUT" }
      Thread.sleep(1)
    }
  }

  private suspend fun withUrgentEventsDispatcher(dispatcher: Runnable, action: suspend () -> Unit) {
    val original = PsiLock.getUrgentEventsDispatcher()
    PsiLock.setUrgentEventsDispatcher(dispatcher)
    try {
      action()
    }
    finally {
      PsiLock.setUrgentEventsDispatcher(original)
    }
  }
}
