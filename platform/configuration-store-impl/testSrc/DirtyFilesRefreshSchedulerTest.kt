// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// The test runs in real time, so the delays of the ladder differ much: a slow machine must not mix them up
private val POLL_PERIOD = 20.milliseconds
private val SHORT_DELAY = RefreshDelay(maxPending = 10, delay = 100.milliseconds)
private val LONG_DELAY = RefreshDelay(maxPending = 100, delay = 2.seconds)

/** Long enough for a refresh after [SHORT_DELAY] to start, if the scheduler wants to start one */
private val SHORT_DELAY_IS_OVER = SHORT_DELAY.delay * 5

private val LADDER = listOf(SHORT_DELAY, LONG_DELAY)
private val IDLE_INTERVAL = 1.seconds

/** The simulated user is active much more often than [IDLE_INTERVAL], so a slow machine does not make the user idle */
private val USER_ACTIVITY_PERIOD = IDLE_INTERVAL / 20

/** Long enough for an on-idle refresh to start, if the scheduler wants to start one */
private val IDLE_REFRESH_IS_OVER = IDLE_INTERVAL * 3

/**
 * [DirtyFilesRefreshScheduler] must start a refresh when it finds pending files, wait longer for more files,
 * and start nothing when there is nothing to refresh, or too much.
 * With the on-idle refresh enabled it must refresh the dirty roots when the user is idle, whatever the count of pending files is.
 * The count of dirty files, the user activity, the gates and the refresh are fakes: the native file watcher does not run in tests.
 */
internal class DirtyFilesRefreshSchedulerTest {
  private val dirtyFilesModCount = AtomicLong()
  private val refreshAllowed = AtomicBoolean(true)
  private val rootsAreDirty = AtomicBoolean(true)
  private val userActivity = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val refreshes = AtomicInteger()

  /** The fake gate. A test replaces it to make the gate wait */
  @Volatile
  private var gate: suspend () -> Boolean = { refreshAllowed.get() }

  /** Runs inside the fake refresh, before it returns */
  @Volatile
  private var duringRefresh: suspend () -> Unit = {}

  private lateinit var scheduler: DirtyFilesRefreshScheduler

  /** Before the scheduler starts, so the user is idle for less than this time */
  private val testStarted = TimeSource.Monotonic.markNow()

  @Test
  fun `a few pending files start one refresh`() = withRunningScheduler {
    filesBecomeDirty(5)

    waitUntil("The poll must find the pending files and start a refresh", timeout = 5.seconds) { refreshes.get() == 1 }
    delay(SHORT_DELAY_IS_OVER)
    assertEquals(1, refreshes.get(), "The refresh took all the pending files, so nothing must start a second one")
  }

  @Test
  fun `no pending files start no refresh`() = withRunningScheduler {
    delay(SHORT_DELAY_IS_OVER)
    assertEquals(0, refreshes.get(), "Nothing became dirty, so the polls must not start a refresh")
  }

  @Test
  fun `files that became dirty before the launch are not pending`() {
    dirtyFilesModCount.set(LONG_DELAY.maxPending + 1) // e.g. each file is dirty when the VFS loads it
    withRunningScheduler {
      filesBecomeDirty(5)

      waitUntil("Only the 5 new files are pending, so the scheduler must not give up", timeout = 5.seconds) { refreshes.get() == 1 }
    }
  }

  @Test
  fun `more files during the wait move the refresh to the longer delay`() = withRunningScheduler {
    filesBecomeDirty(5)
    delay(SHORT_DELAY.delay / 2)
    filesBecomeDirty(50) // 55 pending: more than SHORT_DELAY takes

    delay(SHORT_DELAY_IS_OVER)
    assertEquals(0, refreshes.get(), "More files are pending now, so the refresh must wait for the longer delay")

    waitUntil("The refresh must start after the longer delay", timeout = 10.seconds) { refreshes.get() == 1 }
  }

  @Test
  fun `too many pending files start no refresh until the base is reset`() = withRunningScheduler {
    filesBecomeDirty(LONG_DELAY.maxPending + 1)

    delay(SHORT_DELAY_IS_OVER)
    assertEquals(0, refreshes.get(), "Above the last delay of the ladder the scheduler must give up: the regular refresh takes these files")

    scheduler.resetBase() // a regular refresh of all local roots does it
    filesBecomeDirty(3)
    waitUntil("After the reset the scheduler must work again", timeout = 5.seconds) { refreshes.get() == 1 }
  }

  @Test
  fun `a closed gate starts no refresh, and the files stay pending until it opens`() = withRunningScheduler {
    refreshAllowed.set(false)
    filesBecomeDirty(5)

    delay(SHORT_DELAY_IS_OVER)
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
    delay(SHORT_DELAY_IS_OVER)
    assertEquals(1, refreshes.get(), "The files that a refresh makes dirty must not start the next refresh: it is an endless loop")

    filesBecomeDirty(3)
    waitUntil("The scheduler must still see the files that become dirty after the refresh", timeout = 5.seconds) { refreshes.get() == 2 }
  }

  @Test
  fun `a refresh that fails does not start again on each poll`() = withRunningScheduler {
    duringRefresh = { throw IllegalStateException("the test refresh fails") }
    filesBecomeDirty(5)

    waitUntil("Precondition: the first refresh, which fails", timeout = 5.seconds) { refreshes.get() == 1 }
    delay(SHORT_DELAY_IS_OVER)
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

  @Test
  fun `dirty roots get a refresh when the user is idle, without pending files`() = withRunningScheduler(idleInterval = IDLE_INTERVAL) {
    // the roots are dirty, e.g. by the files that the VFS loads dirty: they are not pending for the ladder

    waitUntil("The on-idle refresh must refresh the dirty roots", timeout = 5.seconds) { refreshes.get() >= 1 }
  }

  @Test
  fun `clean roots get no refresh when the user is idle`() = withRunningScheduler(idleInterval = IDLE_INTERVAL) {
    rootsAreDirty.set(false)
    delay(IDLE_REFRESH_IS_OVER)
    assertEquals(0, refreshes.get(), "No root is dirty, so the on-idle refresh has nothing to refresh")
  }

  @Test
  fun `too many pending files get a refresh when the user is idle`() = withRunningScheduler(idleInterval = IDLE_INTERVAL) {
    whileUserIsActive {
      filesBecomeDirty(LONG_DELAY.maxPending + 1)

      delay(IDLE_REFRESH_IS_OVER)
      assertEquals(0, refreshes.get(), "Above the last delay of the ladder a refresh must not start while the user works")
    }

    waitUntil("The on-idle refresh must take the files that are too many for the ladder", timeout = 5.seconds) { refreshes.get() >= 1 }
  }

  @Test
  fun `without the ladder pending files wait for the on-idle refresh`() = withRunningScheduler(ladder = emptyList(), idleInterval = IDLE_INTERVAL) {
    whileUserIsActive {
      filesBecomeDirty(5)

      delay(IDLE_REFRESH_IS_OVER)
      assertEquals(0, refreshes.get(), "There is no ladder, so pending files must not start a refresh while the user works")
    }

    waitUntil("The on-idle refresh must work without the ladder", timeout = 5.seconds) { refreshes.get() >= 1 }
  }

  @Test
  fun `the on-idle refresh repeats while the roots stay dirty, but not more often than the idle interval`() = withRunningScheduler(idleInterval = IDLE_INTERVAL) {
    // the roots stay dirty, e.g. by a file that each refresh skips

    waitUntil("The on-idle refresh must repeat while the user is idle and the roots are dirty", timeout = 20.seconds) { refreshes.get() >= 3 }
    // real time: a slow machine gives less refreshes, and never more
    val maxRefreshes = (testStarted.elapsedNow() / IDLE_INTERVAL).toInt()
    assertTrue(refreshes.get() <= maxRefreshes, "At most one refresh per idle interval: ${refreshes.get()} refreshes, $maxRefreshes intervals")
  }

  @Test
  fun `a closed gate starts no refresh when the user is idle`() = withRunningScheduler(idleInterval = IDLE_INTERVAL) {
    refreshAllowed.set(false)

    delay(IDLE_REFRESH_IS_OVER)
    assertEquals(0, refreshes.get(), "The gate is closed, so the on-idle refresh must not start")

    refreshAllowed.set(true)
    waitUntil("The on-idle refresh must try again after the gate opens", timeout = 5.seconds) { refreshes.get() >= 1 }
  }

  @Test
  fun `the on-idle refresh waits the idle interval after a long wait of the gate`() = withRunningScheduler(ladder = emptyList(), idleInterval = IDLE_INTERVAL) {
    // as the wait for the project configuration: the gate answers after a long wait, and its first answer is `false`
    var gateAnswered: TimeSource.Monotonic.ValueTimeMark? = null
    gate = {
      if (gateAnswered == null) {
        delay(IDLE_INTERVAL * 2)
        gateAnswered = TimeSource.Monotonic.markNow()
        false
      }
      else {
        true
      }
    }
    var pause: Duration? = null
    duringRefresh = { if (pause == null) pause = gateAnswered!!.elapsedNow() }

    waitUntil("The on-idle refresh must start after the gate opens", timeout = 10.seconds) { pause != null }
    assertTrue(pause!! >= IDLE_INTERVAL,
               "The idle interval counts from the end of the gate wait, so the refresh must not start right after it: pause=$pause")
  }

  @Test
  fun `a long on-idle refresh does not start the next one right after its end`() = withRunningScheduler(ladder = emptyList(), idleInterval = IDLE_INTERVAL) {
    // the roots stay dirty, as with a constant flow of changes
    val pauses = CopyOnWriteArrayList<Duration>()
    var refreshEnded: TimeSource.Monotonic.ValueTimeMark? = null
    duringRefresh = {
      refreshEnded?.let { pauses.add(it.elapsedNow()) }
      delay(IDLE_INTERVAL * 1.5) // the refresh is longer than the idle interval
      refreshEnded = TimeSource.Monotonic.markNow()
    }

    waitUntil("The on-idle refresh must repeat while the roots are dirty", timeout = 20.seconds) { pauses.size >= 2 }
    assertTrue(pauses.all { it >= IDLE_INTERVAL },
               "The idle interval counts from the end of a refresh, so the refresh must not become continuous: pauses=$pauses")
  }

  private fun filesBecomeDirty(count: Long) {
    dirtyFilesModCount.addAndGet(count)
  }

  /** The user works during the [action], and is idle after it */
  private suspend fun whileUserIsActive(action: suspend () -> Unit): Unit = coroutineScope {
    val activityJob = launch {
      while (true) {
        userActivity.emit(Unit)
        delay(USER_ACTIVITY_PERIOD)
      }
    }
    try {
      action()
    }
    finally {
      activityJob.cancelAndJoin()
    }
  }

  private fun withRunningScheduler(
    ladder: List<RefreshDelay> = LADDER,
    idleInterval: Duration? = null,
    test: suspend () -> Unit,
  ): Unit = timeoutRunBlocking(30.seconds) {
    scheduler = DirtyFilesRefreshScheduler(
      dirtyFilesModCount = dirtyFilesModCount::get,
      refreshDelaysLadder = ladder,
      idlePeriodToFullRefresh = idleInterval,
      pollPeriod = POLL_PERIOD,
    )
    val processingJob = Job(coroutineContext.job)
    // launchProcessing() sets the base, so it must run before the test makes files dirty.
    // The fake refresh does not suspend, and the test shares its thread with the scheduler: so when a test sees the count
    // of refreshes grow, that refresh is over, and the scheduler has reset the base.
    // It does not hold for a test that makes [gate] or [duringRefresh] suspend
    scheduler.launchProcessing(
      coroutineScope = CoroutineScope(coroutineContext + processingJob),
      userActivity = userActivity,
      canRefresh = { gate() },
      refresh = {
        // as the real refresh: nothing to do without dirty roots
        if (rootsAreDirty.get()) {
          refreshes.incrementAndGet()
          duringRefresh()
          RefreshResult.CHANGED
        }
        else {
          RefreshResult.NOT_NEEDED
        }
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