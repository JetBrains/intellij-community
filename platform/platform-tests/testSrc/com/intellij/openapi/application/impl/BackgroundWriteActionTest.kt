// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.concurrency.currentThreadContext
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.ReadAction.CannotReadException
import com.intellij.openapi.application.ReadWriteActionSupport
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.WriteActionListener
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.WriteIntentReadActionListener
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readAndBackgroundWriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.rw.PlatformReadWriteActionSupport
import com.intellij.openapi.application.useBackgroundWriteAction
import com.intellij.openapi.application.useTrueSuspensionForWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.Cancellation
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.application
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.EDT
import io.kotest.assertions.withClue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime

@TestApplication
class BackgroundWriteActionTest {

  companion object {
    @BeforeAll
    @JvmStatic
    fun ensureBackgroundWriteActionEnabled() {
      Assumptions.assumeTrue(useBackgroundWriteAction) {
        "This test suite requires enabled background write actions"
      }
    }
  }

  @Test
  fun primitive(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      backgroundWriteAction {
        assertNotEdt()
      }
    }
  }

  @Test
  fun exclusion(): Unit = timeoutRunBlocking(context = Dispatchers.Default, timeout = 30.seconds) {
    val readCounter = AtomicInteger()
    val writeCounter = AtomicInteger()

    fun assertExclusive(read: Boolean) {
      if (read) {
        readCounter.incrementAndGet()
        val writeValue = writeCounter.get()
        assertThat(writeValue).isEqualTo(0)
        readCounter.decrementAndGet()
      }
      else {
        val writeValue = writeCounter.incrementAndGet()
        val readValue = readCounter.get()
        assertThat(readValue).isEqualTo(0)
        assertThat(writeValue).isEqualTo(1)
        writeCounter.decrementAndGet()
      }
    }

    repeat(2000) {
      launch {
        backgroundWriteAction {
          assertExclusive(read = false)
        }
      }
      launch {
        readAction {
          assertExclusive(read = true)
        }
      }
      launch(Dispatchers.EDT) {
        readAction {
          assertExclusive(read = true)
        }
      }
      launch(Dispatchers.EDT) {
        edtWriteAction {
          assertExclusive(read = false)
        }
      }
    }
  }

  @Suppress("ForbiddenInSuspectContextMethod")
  fun modality(action: suspend CoroutineScope.() -> Unit) = runWithModalProgressBlocking(ModalTaskOwner.guess(), "", action = action)

  suspend fun modalProgress(action: suspend CoroutineScope.() -> Unit) = withContext(Dispatchers.EDT) {
    modality(action)
  }

  fun assertNoRead() {
    Assertions.assertFalse(application.isReadAccessAllowed)
  }

  fun assertNoWrite() {
    Assertions.assertFalse(application.isWriteAccessAllowed)
  }

  fun assertNoWil() {
    Assertions.assertFalse(application.isWriteIntentLockAcquired)
  }

  fun assertRead() {
    Assertions.assertTrue(application.isReadAccessAllowed)
  }

  fun assertWrite() {
    Assertions.assertTrue(application.isWriteAccessAllowed)
  }

  fun assertWil() {
    Assertions.assertTrue(application.isWriteIntentLockAcquired)
  }

  fun assertNotEdt() {
    Assertions.assertFalse(EDT.isCurrentThreadEdt())
  }

  fun assertEdt() {
    Assertions.assertTrue(EDT.isCurrentThreadEdt())
  }

  @Test
  fun `modal progress with pending bg wa`(): Unit = concurrencyTest {
    launch {
      checkpoint(2)
      backgroundWriteAction {}
    }
    modalProgress {
      checkpoint(1)
      assertNoWrite()
      assertNoWil()
      backgroundWriteAction {
        checkpoint(3)
        assertNotEdt()
      }
      checkpoint(4)
    }
  }

  @Test
  fun `modal progress with pending edt wa`(): Unit = concurrencyTest {
    launch {
      checkpoint(2)
      edtWriteAction {
        checkpoint(5)
      }
    }
    modalProgress {
      checkpoint(1)
      assertNoWrite()
      assertNoWil()
      backgroundWriteAction {
        checkpoint(3)
        assertNotEdt()
      }
      checkpoint(4)
    }
  }

  @Test
  fun `bg wa in modal progress with pending ra`(): Unit = concurrencyTest {
    val writeActionTaken = AtomicBoolean(false)
    val readActionTaken = AtomicBoolean(false)
    val writeActionCompleted = AtomicBoolean(false)
    launch {
      readAction {
        try {
          readActionTaken.set(true)
          if (!writeActionCompleted.get()) {
            checkpoint(1)
            while (true) {
              assertFalse(writeActionTaken.get())
              Cancellation.checkCancelled()
            }
          }
        }
        finally {
          readActionTaken.set(false)
        }
      }
    }
    modalProgress {
      checkpoint(2)
      assertNoWrite()
      assertNoWil()
      backgroundWriteAction {
        writeActionTaken.set(true)
        checkpoint(3)
        assertNotEdt()
        assertFalse(readActionTaken.get())
        writeActionTaken.set(false)
        writeActionCompleted.set(true)
      }
      checkpoint(4)
    }
  }

  @Test
  fun `double modal progress`(): Unit = concurrencyTest {
    launch {
      checkpoint(2)
      backgroundWriteAction {}
      checkpoint(8)
    }
    modalProgress {
      launch {
        checkpoint(1)
        backgroundWriteAction {}
        checkpoint(6)
      }
      modalProgress {
        checkpoint(3)
        backgroundWriteAction {
          checkpoint(4)
          assertNotEdt()
        }
        checkpoint(5)
      }
      checkpoint(7)
    }
    checkpoint(9)
  }

  @Test
  fun `edt and bg wa interoperation`(): Unit = concurrencyTest {
    launch {
      checkpoint(1)
      backgroundWriteAction {
        checkpoint(2)
        checkpoint(4)
      }
      checkpoint(7)
    }
    launch {
      checkpoint(3)
      checkpoint(5)
      edtWriteAction {
        checkpoint(6)
        checkpoint(8)
      }
      checkpoint(9)
    }
  }

  @Test
  fun `invokeLater in modal progress`(): Unit = concurrencyTest {
    modalProgress {
      launch {
        checkpoint(2)
        backgroundWriteAction {
          checkpoint(4)
        }
        checkpoint(6)
      }
      application.invokeLater {
        WriteAction.run<Throwable> {
          checkpoint(1)
        }
        checkpoint(3)
      }
      checkpoint(5)
      application.invokeLater {
        checkpoint(7)
        WriteAction.run<Throwable> {
          checkpoint(8)
        }
      }
    }
  }

  @Test
  fun `multiple background wa`(): Unit = concurrencyTest {
    launch {
      checkpoint(1)
      backgroundWriteAction {
        checkpoint(2)
      }
      checkpoint(4)
    }
    launch {
      checkpoint(3)
      backgroundWriteAction {
        checkpoint(5)
      }
    }
  }

  @Test
  fun `read action in modality can proceed when background wa is running`(): Unit = concurrencyTest {
    launch {
      checkpoint(3)
      backgroundWriteAction {
        checkpoint(8)
      }
    }
    modalProgress {
      launch {
        checkpoint(2)
        backgroundWriteAction {
          checkpoint(5)
        }
      }
      modalProgress {
        checkpoint(1)
        readAction {
          checkpoint(4)
        }
      }
      checkpoint(6)
      readAction {
        checkpoint(7)
      }
    }
  }

  @Test
  fun `low-level read actions can proceed when modal progress is active`(): Unit = concurrencyTest {
    launch {
      checkpoint(2)
      readAction {
        checkpoint(4)
      }
      checkpoint(6)
    }
    modalProgress {
      checkpoint(1)
      checkpoint(3)
      readAction {
        checkpoint(5)
      }
      checkpoint(7)
    }
  }

  @Test
  fun `mid-level read actions are not aborted by a low-level write action`(): Unit = concurrencyTest {
    launch {
      checkpoint(2)
      backgroundWriteAction {
      }
    }
    modalProgress {
      launch {
        checkpoint(3)
        readAction {
          checkpoint(5)
        }
      }
      modalProgress {
        checkpoint(1)
        readAction {
          checkpoint(4)
        }
      }
    }
  }

  @Test
  fun `mid-level read actions are aborted by a mid-level write action`(): Unit = concurrencyTest {
    launch {
      checkpoint(2)
      checkpoint(5)
      backgroundWriteAction {
        checkpoint(11)
      }
    }
    modalProgress {
      launch {
        checkpoint(3)
        checkpoint(7)
        readAction {
          checkpoint(10)
        }
      }
      launch {
        checkpoint(4)
        checkpoint(6)
        backgroundWriteAction {
          checkpoint(10)
        }
      }
      modalProgress {
        checkpoint(1)
        checkpoint(8)
        readAction {
          checkpoint(9)
        }
      }
    }
  }

  @Suppress("ForbiddenInSuspectContextMethod", "OPT_IN_USAGE")
  @Test
  fun `switch to EDT under read action does not cause an error`() = concurrencyTest {
    // unfortunately, our action actions subsystem contains highly non-idiomatic code like the following
    // even if this code is questionable, we will support the old contracts for now
    runBlockingCancellable {
      readAction {
        GlobalScope.launch(currentThreadContext() + Dispatchers.EDT) {
        }
      }.join()
    }
  }

  @Test
  fun `write lock parallelization`() = timeoutRunBlocking {
    edtWriteAction {
      runBlockingCancellable {
        assertRead()
        assertWrite() // since the lock is parallelized
        assertWil()
      }
    }
  }

  @Test
  fun `opaqueness of suspending write action`() = concurrencyTest {
    val backgroundWaRunning = AtomicBoolean(false)
    launch {
      checkpoint(2)
      checkpoint(4)
      backgroundWriteAction {
        backgroundWaRunning.set(true)
        checkpoint(9)
      }
    }
    checkpoint(1)
    edtWriteAction {
      checkpoint(3)
      (application as ApplicationImpl).executeSuspendingWriteAction(null, "") {
        checkpoint(5)
        Thread.sleep(1000)
        assertFalse(backgroundWaRunning.get())
        checkpoint(6)
      }
      checkpoint(7)
    }
    checkpoint(8)
  }

  @RepeatedTest(100)
  fun `write access allowed inside explicit WA`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    repeat(1000) {
      launch {
        edtWriteAction {
          ApplicationManager.getApplication().assertWriteAccessAllowed()
        }
      }
      launch {
        backgroundWriteAction {
          ApplicationManager.getApplication().assertWriteAccessAllowed()
        }
      }
    }
  }

  @Test
  fun `prevention of WA is thread-local`(): Unit = concurrencyTest {
    launch {
      val cleanup = application.threadingSupport.prohibitWriteActionsInside()
      try {
        checkpoint(1)
        checkpoint(4)
        assertThrows<IllegalStateException> {
          application.runWriteAction { }
        }
        checkpoint(5)
      }
      finally {
        cleanup()
      }
    }
    launch {
      checkpoint(2)
      backgroundWriteAction { // can safely start
      }
      checkpoint(3)
    }
  }

  @OptIn(ExperimentalTime::class)
  @RepeatedTest(100)
  fun `cancellation of read action with pending background WA when modality happens`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    launch(Dispatchers.EDT) {
      delay(Random.nextInt(1, 10).milliseconds)
      modalProgress {
      }
    }
    coroutineScope {
      val writeActionRun = AtomicBoolean(false)
      repeat(1) {
        launch {
          delay(Random.nextInt(1, 10).milliseconds)
          readAction {
            while (!writeActionRun.get()) {
              ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled(ProgressManager.getInstance().progressIndicator)
            }
          }
        }
      }

      launch {
        delay(Random.nextInt(1, 10).milliseconds)
        backgroundWriteAction {
          writeActionRun.set(true)
        }
      }

    }
  }

  /**
   * Regression test for a missed write-action-priority cancellation during a suspending write action.
   *
   * A suspending write action ([com.intellij.openapi.application.ThreadingSupport.executeSuspendingWriteAction])
   * temporarily downgrades the outer write action to a write-intent lock and advances the write-stack base past it. A
   * write action that becomes pending inside that window is the outermost write action relative to the base, so it must
   * fire `beforeWriteActionStart` -- the event [com.intellij.openapi.progress.util.ProgressIndicatorUtilService] uses to
   * cancel read actions running with write-action priority.
   *
   * The firing used to be gated on a literally-empty write-action stack, which is never empty during the window (the
   * downgraded outer write action is still on the stack). As a result the write-priority read was never canceled and the
   * pending write upgrade waited forever on the never-draining read -- observed in the wild as an IDE freeze where a
   * "Scanning" thread kept calling [ProgressManager.checkCanceled] under `runInReadActionWithWriteActionPriority` while
   * the EDT was stuck trying to start a write action.
   */
  @Suppress("DEPRECATION")
  @Test
  fun `write action pending inside a suspending write action cancels a write-priority read`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default, timeout = 30.seconds) {
      val readStarted = Job()
      val readCanceled = AtomicBoolean(false)
      edtWriteAction {
        // downgrades the outer (EDT) write action to a write-intent lock and advances the write-stack base past it
        application.threadingSupport.executeSuspendingWriteAction {
          launch(Dispatchers.Default) {
            ProgressIndicatorUtils.runInReadActionWithWriteActionPriority({
              readStarted.complete()
              // spin with write-action priority; a pending write action must cancel this read.
              // bounded so that on the buggy code path the test fails with a clear assertion instead of hanging.
              val deadlineNs = System.nanoTime() + 15.seconds.inWholeNanoseconds
              try {
                while (System.nanoTime() < deadlineNs) {
                  ProgressManager.checkCanceled()
                }
              }
              catch (_: ProcessCanceledException) {
                readCanceled.set(true)
              }
            }, null)
          }
          // make sure the read holds a read permit and registered its write-action-priority cancellation
          readStarted.asCompletableFuture().join()
          // this write action becomes pending during the downgrade window; it must cancel the read above
          runWriteAction { }
        }
      }
      assertTrue(readCanceled.get(), "the write-priority read must be canceled by the write action pending inside the suspending write action")
    }

  /**
   * This test is not set in stone; if you feel that the platform is ready to block same-level read actions, the feel free to adjust the test.
   */
  @Test
  fun `same-level pending WA does not prevent same-level RA`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val job1 = Job()
    launch {
      modalProgress {
        job1.join()
        delay(100)
      }
    }
    launch {
      delay(10)
      backgroundWriteAction {  // pending
        Assertions.assertTrue { job1.isCompleted }
      }
    }
    delay(50)
    readAction { // must start regardless of the pending WA, because WA is free
      job1.complete()
    }
  }

  @Test
  fun `same-level ra gets canceled when modal progress exists and there is a pending WA`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    launch {
      modalProgress {
        delay(100)
      }
    }
    val counter = AtomicInteger()
    val bgWaCompleted = AtomicBoolean(false)

    launch {
      delay(10)
      backgroundWriteAction {  // pending
        Assertions.assertTrue { counter.get() == 1 }
        bgWaCompleted.set(true)
      }
    }
    delay(50)
    readAction { // must start regardless of the pending WA, because WA is free
      if (counter.get() == 0) {
        assertFalse(bgWaCompleted.get())
        while (true) {
          try {
            Cancellation.checkCancelled()
          } catch (e : Throwable) {
            counter.incrementAndGet()
            throw e
          }
        }
      } else {
        assertTrue(bgWaCompleted.get())
      }
    }
    Assertions.assertEquals(1, counter.get())
  }

  /**
   * The end of a lock parallelization cancels the read actions with write action priority when a write action waits for the lock of EDT.
   * A canceled read action starts again at once. The platform must refuse this new attempt, because no later event cancels it.
   */
  @Test
  fun `write-priority read action does not start at the end of lock parallelization when WA is pending`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val application = ApplicationManagerEx.getApplicationEx()
    val writeActionPendingAtTheEnd = AtomicBoolean(false)
    val newAttemptFailure = AtomicReference<Throwable?>()
    application.addWriteIntentReadActionListener(object : WriteIntentReadActionListener {
      override fun beforeWriteLockParallelizationEnds(isWriteActionPending: Boolean) {
        writeActionPendingAtTheEnd.set(isWriteActionPending)
        newAttemptFailure.set(failureOfNewWritePriorityReadAction())
      }
    }, disposable)

    // EDT holds the write-intent lock until this coroutine suspends, so the write action waits for it.
    val writeAction = launch(Dispatchers.Default) {
      backgroundWriteAction { }
    }
    awaitPendingWriteAction()

    val cleanup = application.threadingSupport.parallelizeLock(false).second
    cleanup()

    assertTrue(writeActionPendingAtTheEnd.get(), "The write action must wait at the end of the lock parallelization")
    Assertions.assertInstanceOf(CannotReadException::class.java, newAttemptFailure.get()) {
      "A write action is pending, so the platform must refuse a new read action with write action priority"
    }
    writeAction.join()
  }

  /**
   * A write action can ask for the lock of EDT while the listeners of the end of a lock parallelization run.
   * From that moment, the platform must refuse a new read action with write action priority.
   */
  @Test
  fun `write-priority read action does not start when WA becomes pending at the end of lock parallelization`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val application = ApplicationManagerEx.getApplicationEx()
    val writeAction = AtomicReference<Job>()
    val newAttemptFailure = AtomicReference<Throwable?>()
    application.addWriteIntentReadActionListener(object : WriteIntentReadActionListener {
      override fun beforeWriteLockParallelizationEnds(isWriteActionPending: Boolean) {
        writeAction.set(launch(Dispatchers.Default) {
          backgroundWriteAction { }
        })
        awaitPendingWriteAction()
        newAttemptFailure.set(failureOfNewWritePriorityReadAction())
      }
    }, disposable)

    val cleanup = application.threadingSupport.parallelizeLock(false).second
    cleanup()

    Assertions.assertInstanceOf(CannotReadException::class.java, newAttemptFailure.get()) {
      "A write action is pending, so the platform must refuse a new read action with write action priority"
    }
    writeAction.get().join()
  }

  /**
   * Blocks the current thread until a write action waits for the lock.
   * EDT does not suspend here, so it keeps the write-intent lock, and the write action cannot start.
   */
  private fun awaitPendingWriteAction() {
    val application = ApplicationManagerEx.getApplicationEx()
    val deadlineNs = System.nanoTime() + 5.seconds.inWholeNanoseconds
    while (!application.isWriteActionPending) {
      check(System.nanoTime() < deadlineNs) { "No write action is pending" }
      Thread.sleep(1)
    }
  }

  /**
   * Runs a read action with write action priority on a background thread, as a canceled read action does when it starts again.
   * Returns the failure of the read action, or `null` when its body ran.
   */
  private fun failureOfNewWritePriorityReadAction(): Throwable? {
    val readAction = AppExecutorUtil.getAppExecutorService().submit(Runnable {
      ReadAction.computeCancellableUnsafe<Unit, Nothing> { }
    })
    try {
      readAction.get(5, TimeUnit.SECONDS)
      return null
    }
    catch (e: ExecutionException) {
      return e.cause
    }
  }

  @Test
  fun `prompt cancellation of pending wa does not break subsequent ra`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val future = Job(coroutineContext.job)
    launch {
      readAction {
        future.asCompletableFuture().join()
      }
    }
    val pendingWa = launch {
      Thread.sleep(50)
      backgroundWriteAction {
        Assertions.fail<Nothing>("Should not start")
      }
    }
    delay(10)
    pendingWa.cancelAndJoin()
    future.cancel()
    readAction {
    }
  }


  @Test
  fun `runWhenWriteActionIsCompleted executes immediately when no write action`() {
    val executed = AtomicBoolean(false)

    application.threadingSupport.runWhenWriteActionIsCompleted {
      executed.set(true)
    }

    withClue("Action should execute immediately") {
      assertThat(executed.get()).isTrue
    }
  }

  @Test
  fun `runWhenWriteActionIsCompleted is not executed when write action is running`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val executed = AtomicBoolean(false)

    val job = Job(coroutineContext.job)
    val waJob = launch {
      backgroundWriteAction {
        job.asCompletableFuture().join()
      }
    }
    delay(100)
    application.threadingSupport.runWhenWriteActionIsCompleted {
      executed.set(true)
    }
    assertThat(executed.get()).isFalse
    job.complete()
    waJob.join()
    assertThat(executed.get()).isTrue
  }


  @Test
  fun `runWhenWriteActionIsCompleted is not executed when write action is pending`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val executed = AtomicBoolean(false)
    val job = Job(coroutineContext.job)
    launch {
      readAction {
        job.asCompletableFuture().join()
      }
    }
    delay(50)
    val waJob = launch {
      backgroundWriteAction {
      }
    }
    delay(50)
    application.threadingSupport.runWhenWriteActionIsCompleted {
      executed.set(true)
    }
    assertThat(executed.get()).isFalse
    job.complete()
    waJob.join()
    assertThat(executed.get()).isTrue
  }

  @Test
  fun `conditional invokeLater with read action`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val job = Job(coroutineContext.job)
    application.invokeLater({}, {
      if (EDT.isCurrentThreadEdt()) {
        job.asCompletableFuture().join()
        runReadAction { true }
      }
      else {
        false
      }
    })
    backgroundWriteAction {
      job.complete()
      application.invokeLater {}
    }
  }

  @Test
  fun `runWhenWriteActionIsCompleted is executed when lock is parallelized`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val executed = AtomicBoolean(false)
    val job = Job(coroutineContext.job)
    launch(Dispatchers.Default) {
      readAction {
        job.asCompletableFuture().join()
      }
    }
    Thread.sleep(50)
    val waJob = launch(Dispatchers.Default) {
      backgroundWriteAction {
      }
    }
    Thread.sleep(50)
    application.threadingSupport.runWhenWriteActionIsCompleted {
      executed.set(true)
    }
    assertThat(executed.get()).isFalse
    val clenanup = application.threadingSupport.parallelizeLock(true).second
    try {
      assertThat(executed.get()).isTrue
    } finally {
      clenanup()
    }
    job.complete()
    waJob.join()
  }


  @Test
  fun `no thread starvation because of many suspended read action`(): Unit = timeoutRunBlocking {
    Assumptions.assumeTrue(useTrueSuspensionForWriteAction) {
      "Without true suspension, thread starvation is difficult to overcome"
    }
    val job = Job(coroutineContext.job)
    launch(Dispatchers.EDT) {
      job.asCompletableFuture().join()
    }
    delay(50)
    repeat(1000) {
      launch(Dispatchers.Default) {
        backgroundWriteAction {}
      }
    }
    delay(100)
    withContext(Dispatchers.Default) {
      // pending background write action should not stop this computation from execution
    }
    job.complete()
  }

  @Test
  fun `invokeAndWait works in post-write-action listener`() = timeoutRunBlocking {
    val threadingSupport = application.threadingSupport
    val listener = object : WriteActionListener {
      override fun afterWriteActionFinished(action: Class<*>) {
        application.invokeAndWait { }
      }
    }
    try {
      threadingSupport.addWriteActionListener(listener)
      backgroundWriteAction {
      }
    }
    finally {
      threadingSupport.removeWriteActionListener(listener)
    }
  }

  @Test
  fun `rogue read action during reacquisition of write lock of writeAction`(): Unit = timeoutRunBlocking {
    val job = Job(coroutineContext.job)
    withContext(Dispatchers.EDT) {
      edtWriteAction {
        (application as ApplicationImpl).executeSuspendingWriteAction(null, "") {
          launch(Dispatchers.Default) {
            readAction {
              job.asCompletableFuture().join()
            }
          }
          Thread.sleep(50)
          launch(Dispatchers.Default) {
            delay(100)
            launch {
              readAction {
              }
            }
            delay(50)
            job.complete()
            assertTrue(ApplicationManagerEx.getApplicationEx().isWriteActionPending)
          }
        }
      }
    }
  }

  @Suppress("ControlFlowWithEmptyBody")
  @ParameterizedTest()
  @ValueSource(booleans = [true, false])
  fun `no deadlock because of AWT lock on top of read action`(isPlainWrite: Boolean) = concurrencyTest() {
    val awtLock = (object : Component() {}).treeLock
    launch(Dispatchers.UiWithModelAccess) {
      synchronized(awtLock) {
        checkpoint(1)
        checkpoint(5)
        while (!ApplicationManagerEx.getApplicationEx().isWriteActionPending) {
        }
        Thread.sleep(1)
        runReadAction {
          checkpoint(6)
        }
      }
    }
    launch(Dispatchers.Default) {
      readAction {
        checkpoint(2)
        while (!ApplicationManagerEx.getApplicationEx().isWriteActionPending) {
        }
        Thread.sleep(1)
        checkpoint(4)
        synchronized(awtLock) {
          checkpoint(7)
        }
      }
    }
    launch(Dispatchers.Default) {
      checkpoint(3)
      if (isPlainWrite) {
        backgroundWriteAction {
          checkpoint(8)
        }
      } else {
        readAndBackgroundWriteAction {
          writeAction {
            checkpoint(8)
          }
        }
      }
    }
    checkpoint(9)
  }

  @ParameterizedTest()
  @ValueSource(booleans = [true, false])
  fun `write action cannot be executed multiple times when retried`(isPlainWrite: Boolean) = timeoutRunBlocking {
    val service = application.service<ReadWriteActionSupport>()
    Assumptions.assumeTrue { service is PlatformReadWriteActionSupport }
    service as PlatformReadWriteActionSupport
    repeat(if (isPlainWrite) 1000 else 500) {
      launch(Dispatchers.Default) {
        val counter = AtomicInteger(0)
        if (isPlainWrite) {
          backgroundWriteAction {
            assertEquals(0, counter.getAndIncrement())
          }
        } else {
          readAndBackgroundWriteAction {
            writeAction {
              assertEquals(0, counter.getAndIncrement())
            }
          }
        }
      }

      launch(Dispatchers.Default) {
        service.signalBackgroundWriteActionNeedsToBeRetried()
      }
    }

  }

  @Test
  fun `background write action inside parallelized lock is properly cancellable`() = timeoutRunBlocking {
    modalProgress {
      val raJob = Job(coroutineContext.job)
      val raStarted = Job(coroutineContext.job)
      launch(Dispatchers.Default) {
        readAction {
          raStarted.complete()
          raJob.asCompletableFuture().join()
        }
      }
      raStarted.join()
      modalProgress {
        val job = launch(Dispatchers.Default) {
          backgroundWriteAction {
          }
        }
        Thread.sleep(10)
        job.cancel()
        raJob.complete()
        backgroundWriteAction {  }
      }
    }
  }

  @Test
  fun `starvation stress test`(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    repeat(100) {
      coroutineScope {
        val freezeJob = Job(coroutineContext.job)
        val specialJobFreeze = Job(coroutineContext.job)
        val specialJob = launch(Dispatchers.Default) {
          backgroundWriteAction {
            specialJobFreeze.asCompletableFuture().join()
          }
        }
        launch {
          backgroundWriteAction {
          }
        }
        delay(10)
        repeat(Runtime.getRuntime().availableProcessors() * 3) {
          launch(Dispatchers.Default) {
            freezeJob.asCompletableFuture().join()
          }
        }
        delay(10) // provoke starvation

        launch(Dispatchers.UiWithModelAccess) {
          WriteIntentReadAction.run {
          }
          freezeJob.complete()
        }
        delay(10)
        specialJob.invokeOnCompletion {
          launch(Dispatchers.Default) {
            freezeJob.asCompletableFuture().join()
          }
        }
        specialJobFreeze.complete()
      }
    }

  }

  @Test
  fun `newly added write action listeners are still invoked for pending background write action`(): Unit = concurrencyTest {
    launch {
      runReadActionBlocking {
        checkpoint(1)
        checkpoint(7)
      }
    }
    launch {
      checkpoint(2)
      runWriteAction {
        checkpoint(10)
      }
    }
    checkpoint(3)
    delay(100.milliseconds)
    checkpoint(4)
    application.threadingSupport!!.addWriteActionListener(object : WriteActionListener {
      override fun beforeWriteActionStart(action: Class<*>) {
        checkpoint(5)
      }

      override fun writeActionStarted(action: Class<*>) {
        checkpoint(9)
      }

      override fun writeActionFinished(action: Class<*>) {
        checkpoint(11)
      }

      override fun afterWriteActionFinished(action: Class<*>) {
        checkpoint(12)
      }
    })
    checkpoint(6)
    checkpoint(8)
    checkpoint(13)
  }

}