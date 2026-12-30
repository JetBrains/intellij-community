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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val IDLE_INTERVAL = 1.seconds

/** The simulated user is active much more often than [IDLE_INTERVAL], so a slow machine does not make the user idle */
private val USER_ACTIVITY_PERIOD = IDLE_INTERVAL / 20

/** Long enough for an on-idle refresh to start, if the scheduler wants to start one */
private val IDLE_REFRESH_IS_OVER = IDLE_INTERVAL * 3

/**
 * [OnIdleRefreshScheduler] must refresh the dirty roots when the user is idle, and not more often than once per idle interval.
 * The user activity, the gate and the refresh are fakes.
 */
internal class OnIdleRefreshSchedulerTest {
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

  /** Before the scheduler starts, so the user is idle for less than this time */
  private val testStarted = TimeSource.Monotonic.markNow()

  @Test
  fun `dirty roots get a refresh when the user is idle`() = withRunningScheduler {
    waitUntil("The on-idle refresh must refresh the dirty roots", timeout = 5.seconds) { refreshes.get() >= 1 }
  }

  @Test
  fun `clean roots get no refresh when the user is idle`() = withRunningScheduler {
    rootsAreDirty.set(false)
    delay(IDLE_REFRESH_IS_OVER)
    assertEquals(0, refreshes.get(), "No root is dirty, so the on-idle refresh has nothing to refresh")
  }

  @Test
  fun `dirty roots get no refresh while the user is active`() = withRunningScheduler {
    whileUserIsActive {
      delay(IDLE_REFRESH_IS_OVER)
      assertEquals(0, refreshes.get(), "A refresh must not start while the user works")
    }

    waitUntil("The refresh must start when the user stops to work", timeout = 5.seconds) { refreshes.get() >= 1 }
  }

  @Test
  fun `the on-idle refresh repeats while the roots stay dirty, but not more often than the idle interval`() = withRunningScheduler {
    // the roots stay dirty, e.g. by a file that each refresh skips

    waitUntil("The on-idle refresh must repeat while the user is idle and the roots are dirty", timeout = 20.seconds) { refreshes.get() >= 3 }
    // real time: a slow machine gives less refreshes, and never more
    val maxRefreshes = (testStarted.elapsedNow() / IDLE_INTERVAL).toInt()
    assertTrue(refreshes.get() <= maxRefreshes, "At most one refresh per idle interval: ${refreshes.get()} refreshes, $maxRefreshes intervals")
  }

  @Test
  fun `a closed gate starts no refresh when the user is idle`() = withRunningScheduler {
    refreshAllowed.set(false)

    delay(IDLE_REFRESH_IS_OVER)
    assertEquals(0, refreshes.get(), "The gate is closed, so the on-idle refresh must not start")

    refreshAllowed.set(true)
    waitUntil("The on-idle refresh must try again after the gate opens", timeout = 5.seconds) { refreshes.get() >= 1 }
  }

  @Test
  fun `the on-idle refresh waits the idle interval after a long wait of the gate`() = withRunningScheduler {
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
  fun `a long on-idle refresh does not start the next one right after its end`() = withRunningScheduler {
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

  private fun withRunningScheduler(test: suspend () -> Unit): Unit = timeoutRunBlocking(30.seconds) {
    val processingJob = Job(coroutineContext.job)
    OnIdleRefreshScheduler(IDLE_INTERVAL).launchProcessing(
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
