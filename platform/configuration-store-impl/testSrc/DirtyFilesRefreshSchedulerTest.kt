// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// The test runs in real time, so the delays of the steps differ much: a slow machine must not mix them up
private val POLL_PERIOD = 20.milliseconds
private val SHORT_STEP = DirtyFilesRefreshStep(maxPending = 10, delay = 100.milliseconds)
private val LONG_STEP = DirtyFilesRefreshStep(maxPending = 100, delay = 2.seconds)

/** Long enough for a refresh after [SHORT_STEP] to start, if the scheduler wants to start one */
private val SHORT_STEP_IS_OVER = SHORT_STEP.delay * 5

/**
 * [DirtyFilesRefreshScheduler] must start a refresh when it finds pending files, wait longer for more files,
 * and start nothing when there is nothing to refresh, or too much.
 * The count of dirty files, the gate and the refresh are fakes: the native file watcher does not run in tests.
 */
internal class DirtyFilesRefreshSchedulerTest {
  private val dirtyFilesModCount = AtomicLong()
  private val refreshAllowed = AtomicBoolean(true)
  private val refreshes = AtomicInteger()

  /** Runs inside the fake refresh, before it returns */
  @Volatile
  private var duringRefresh: () -> Unit = {}

  private val scheduler = DirtyFilesRefreshScheduler(
    dirtyFilesModCount = dirtyFilesModCount::get,
    delayLadderSteps = listOf(SHORT_STEP, LONG_STEP),
    pollPeriod = POLL_PERIOD,
  )

  @Test
  fun `a few pending files start one refresh`() = withRunningScheduler {
    filesBecomeDirty(5)

    waitUntil("The poll must find the pending files and start a refresh", timeout = 5.seconds) { refreshes.get() == 1 }
    delay(SHORT_STEP_IS_OVER)
    assertEquals(1, refreshes.get(), "The refresh took all the pending files, so nothing must start a second one")
  }

  @Test
  fun `no pending files start no refresh`() = withRunningScheduler {
    delay(SHORT_STEP_IS_OVER)
    assertEquals(0, refreshes.get(), "Nothing became dirty, so the polls must not start a refresh")
  }

  @Test
  fun `files that became dirty before the launch are not pending`() {
    dirtyFilesModCount.set(LONG_STEP.maxPending + 1) // e.g. each file is dirty when the VFS loads it
    withRunningScheduler {
      filesBecomeDirty(5)

      waitUntil("Only the 5 new files are pending, so the scheduler must not give up", timeout = 5.seconds) { refreshes.get() == 1 }
    }
  }

  @Test
  fun `more files during the wait move the refresh to the longer step`() = withRunningScheduler {
    filesBecomeDirty(5)
    delay(SHORT_STEP.delay / 2)
    filesBecomeDirty(50) // 55 pending: more than SHORT_STEP takes

    delay(SHORT_STEP_IS_OVER)
    assertEquals(0, refreshes.get(), "The pending files moved to the longer step, so the refresh must wait for its delay")

    waitUntil("The refresh must start after the delay of the longer step", timeout = 10.seconds) { refreshes.get() == 1 }
  }

  @Test
  fun `too many pending files start no refresh until the base is reset`() = withRunningScheduler {
    filesBecomeDirty(LONG_STEP.maxPending + 1)

    delay(SHORT_STEP_IS_OVER)
    assertEquals(0, refreshes.get(), "Above the last step the scheduler must give up: the regular refresh takes these files")

    scheduler.resetBase() // a regular refresh of all local roots does it
    filesBecomeDirty(3)
    waitUntil("After the reset the scheduler must work again", timeout = 5.seconds) { refreshes.get() == 1 }
  }

  @Test
  fun `a closed gate starts no refresh, and the files stay pending until it opens`() = withRunningScheduler {
    refreshAllowed.set(false)
    filesBecomeDirty(5)

    delay(SHORT_STEP_IS_OVER)
    assertEquals(0, refreshes.get(), "The gate is closed, so the refresh must not start")

    refreshAllowed.set(true)
    waitUntil("The files that the closed gate left pending must get a refresh", timeout = 5.seconds) { refreshes.get() == 1 }
  }

  @Test
  fun `files that become dirty during a refresh do not start the next refresh`() = withRunningScheduler {
    // a refresh makes files dirty itself, e.g. each file that its events create. On each refresh, as the worst case
    duringRefresh = { filesBecomeDirty(2) }
    filesBecomeDirty(5)

    waitUntil("Precondition: the first refresh", timeout = 5.seconds) { refreshes.get() == 1 }
    delay(SHORT_STEP_IS_OVER)
    assertEquals(1, refreshes.get(), "The files that a refresh makes dirty must not start the next refresh: it is an endless loop")

    filesBecomeDirty(3)
    waitUntil("The scheduler must still see the files that become dirty after the refresh", timeout = 5.seconds) { refreshes.get() == 2 }
  }

  @Test
  fun `a refresh that fails does not start again on each poll`() = withRunningScheduler {
    duringRefresh = { throw IllegalStateException("the test refresh fails") }
    filesBecomeDirty(5)

    waitUntil("Precondition: the first refresh, which fails", timeout = 5.seconds) { refreshes.get() == 1 }
    delay(SHORT_STEP_IS_OVER)
    assertEquals(1, refreshes.get(), "The same pending files must not start the failed refresh again and again")

    filesBecomeDirty(3)
    waitUntil("A failed refresh must not stop the scheduler: new dirty files get a refresh", timeout = 5.seconds) { refreshes.get() == 2 }
  }

  @Test
  fun `the scheduler works after the count of dirty files starts again`() = withRunningScheduler {
    filesBecomeDirty(5)
    waitUntil("Precondition: the first refresh sets the base to 5", timeout = 5.seconds) { refreshes.get() == 1 }

    dirtyFilesModCount.set(3) // the VFS reconnected: the count is less than the base now
    waitUntil("A count below the base means a new VFS: its 3 dirty files must get a refresh", timeout = 5.seconds) { refreshes.get() == 2 }
  }

  private fun filesBecomeDirty(count: Long) {
    dirtyFilesModCount.addAndGet(count)
  }

  private fun withRunningScheduler(test: suspend () -> Unit): Unit = timeoutRunBlocking(30.seconds) {
    val processingJob = Job(coroutineContext.job)
    // launchProcessing() sets the base, so it must run before the test makes files dirty.
    // The fake refresh does not suspend, and the test shares its thread with the scheduler: so when a test sees the count
    // of refreshes grow, that refresh is over, and the scheduler has reset the base
    scheduler.launchProcessing(
      coroutineScope = CoroutineScope(coroutineContext + processingJob),
      refreshRejectReason = { if (refreshAllowed.get()) null else "the test closed the gate" },
      refresh = {
        refreshes.incrementAndGet()
        duringRefresh()
      },
    )
    try {
      test()
    }
    finally {
      processingJob.cancelAndJoin()
    }
  }
}