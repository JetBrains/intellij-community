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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// The test runs in real time, so the delays differ much: a slow machine must not mix them up
private val POLL_PERIOD = 20.milliseconds
private val MIN_DELAY = 200.milliseconds
private val MAX_DELAY = 800.milliseconds
private const val MAX_NEW_FILES_AFTER_BURST = 10L

/** Many more files than [MAX_NEW_FILES_AFTER_BURST] */
private const val MANY_FILES = 100_000L

/** A refresh that starts earlier did not wait for the last delay: 200 + 400 + 800 ms */
private val ALL_DELAYS = MIN_DELAY + MIN_DELAY * 2 + MAX_DELAY

/** Long enough for a refresh of a few files to start, if the scheduler wants to start one */
private val MIN_DELAY_IS_OVER = MIN_DELAY * 4

/** Longer than [MIN_DELAY_IS_OVER]: a follow-up refresh must not look like a refresh of pending files */
private val FOLLOW_UP_DELAY = MIN_DELAY_IS_OVER * 2

/** Long enough for a follow-up refresh to start, if the scheduler wants to start one */
private val FOLLOW_UP_IS_OVER = FOLLOW_UP_DELAY * 2

/**
 * [DirtyFilesRefreshScheduler] must start a refresh when it finds pending files, wait for the end of a burst of changes, but not forever,
 * and start nothing when there is nothing to refresh. If a refresh leaves the roots dirty, a follow-up refresh must take them.
 * The count of dirty files, the gates and the refresh are fakes: the native file watcher does not run in tests.
 */
internal class DirtyFilesRefreshSchedulerTest {
  private val dirtyFilesModCount = AtomicLong()
  private val refreshAllowed = AtomicBoolean(true)
  private val refreshes = AtomicInteger()
  private val rootsAreDirty = AtomicBoolean()

  /** The result of the fake refresh, if the roots are dirty */
  @Volatile
  private var refreshResult = RefreshResult.CHANGED

  /** Runs inside the fake refresh, before it returns */
  @Volatile
  private var duringRefresh: suspend () -> Unit = {}

  private lateinit var scheduler: DirtyFilesRefreshScheduler

  @Test
  fun `a few pending files start one refresh`() = withRunningScheduler {
    val changed = TimeSource.Monotonic.markNow()
    filesBecomeDirty(5)

    waitUntil("The poll must find the pending files and start a refresh", timeout = 5.seconds) { refreshes.get() == 1 }
    assertTrue(changed.elapsedNow() < ALL_DELAYS, "A few files are not a burst, so the refresh must not wait for all the delays")
    delay(MIN_DELAY_IS_OVER)
    assertEquals(1, refreshes.get(), "The refresh took all the pending files, so nothing must start a second one")
  }

  @Test
  fun `no pending files start no refresh`() = withRunningScheduler {
    delay(MIN_DELAY_IS_OVER)
    assertEquals(0, refreshes.get(), "Nothing became dirty, so the polls must not start a refresh")
  }

  @Test
  fun `files that became dirty before the launch wait for the follow-up refresh`() {
    filesBecomeDirty(MANY_FILES) // e.g. each file is dirty when the VFS loads it
    withRunningScheduler {
      delay(MIN_DELAY_IS_OVER)
      assertEquals(0, refreshes.get(), "Nothing became dirty after the launch, so there are no pending files")

      waitUntil("The follow-up refresh must take the dirty files: the scheduler can't notice their changes", timeout = 10.seconds) { refreshes.get() == 1 }
    }
  }

  @Test
  fun `a short burst does not wait for the max delay`() = withRunningScheduler {
    val changed = TimeSource.Monotonic.markNow()
    filesBecomeDirty(MANY_FILES)

    waitUntil("The burst must get a refresh, whatever its size is", timeout = 5.seconds) { refreshes.get() == 1 }
    assertTrue(changed.elapsedNow() < ALL_DELAYS, "Nothing becomes dirty after the first delay, so the refresh must start after the second one")
  }

  @Test
  fun `a long burst becomes one refresh`() = withRunningScheduler {
    repeat(6) {
      filesBecomeDirty(MANY_FILES)
      delay(MIN_DELAY / 2)
      assertEquals(0, refreshes.get(), "The burst goes on, so the refresh must wait")
    }

    waitUntil("The refresh must start after the burst", timeout = 5.seconds) { refreshes.get() == 1 }
    delay(MAX_DELAY * 2)
    assertEquals(1, refreshes.get(), "One refresh must take the whole burst")
  }

  @Test
  fun `an endless stream of changes does not postpone the refresh forever`() = withRunningScheduler {
    waitUntil("The refresh must start after the max delay, although the stream goes on", timeout = 10.seconds) {
      filesBecomeDirty(MANY_FILES) // on each check of the condition
      refreshes.get() >= 2
    }
  }

  @Test
  fun `another refresh during the delay takes the files`() = withRunningScheduler {
    filesBecomeDirty(5)
    delay(MIN_DELAY / 2)
    scheduler.resetBase() // a regular refresh of all local roots does it

    delay(MIN_DELAY_IS_OVER)
    assertEquals(0, refreshes.get(), "The other refresh took the files, so the scheduler has nothing to refresh")
  }

  @Test
  fun `a closed gate starts no refresh, and the files stay pending until it opens`() = withRunningScheduler {
    refreshAllowed.set(false)
    filesBecomeDirty(5)

    delay(MIN_DELAY_IS_OVER)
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
    delay(MIN_DELAY_IS_OVER)
    assertEquals(1, refreshes.get(), "The files that a refresh makes dirty must not start the next refresh: it is an endless loop")

    filesBecomeDirty(3)
    waitUntil("The scheduler must still see the files that become dirty after the refresh", timeout = 5.seconds) { refreshes.get() == 2 }
  }

  @Test
  fun `a refresh that fails does not start again on each poll`() = withRunningScheduler {
    duringRefresh = { throw IllegalStateException("the test refresh fails") }
    filesBecomeDirty(5)

    waitUntil("Precondition: the first refresh, which fails", timeout = 5.seconds) { refreshes.get() == 1 }
    delay(MIN_DELAY_IS_OVER)
    assertEquals(1, refreshes.get(), "The same pending files must not start the failed refresh again and again")

    filesBecomeDirty(3)
    waitUntil("A failed refresh must not stop the scheduler: new dirty files get a refresh", timeout = 5.seconds) { refreshes.get() == 2 }
  }

  @Test
  fun `the scheduler works after the count of dirty files starts again`() = withRunningScheduler {
    filesBecomeDirty(5)
    waitUntil("Precondition: the first refresh sets the base to 5", timeout = 5.seconds) { refreshes.get() == 1 }

    rootsAreDirty.set(true)
    dirtyFilesModCount.set(3) // the VFS reconnected: the count is less than the base now
    waitUntil("A count below the base means a new VFS: its 3 dirty files must get a refresh", timeout = 5.seconds) { refreshes.get() == 2 }
  }

  @Test
  fun `a refresh that leaves dirty roots gets one follow-up refresh`() = withRunningScheduler {
    duringRefresh = {
      if (refreshes.get() == 2) refreshResult = RefreshResult.NOT_CHANGED // nothing changed on disk since the first refresh
      filesBecomeDirty(1) // each refresh leaves a dirty file, e.g. a file that it can't clean
    }
    filesBecomeDirty(5)

    waitUntil("The follow-up refresh must start: the first refresh left dirty roots", timeout = 10.seconds) { refreshes.get() == 2 }
    delay(FOLLOW_UP_IS_OVER)
    assertEquals(2, refreshes.get(), "The follow-up refresh changed nothing, so it must not repeat: with a file that is always dirty it is endless")
  }

  @Test
  fun `a follow-up refresh that finds changes gets its own follow-up`() = withRunningScheduler {
    duringRefresh = {
      if (refreshes.get() <= 2) rootsAreDirty.set(true) // the first two refreshes create files
    }
    filesBecomeDirty(5)

    waitUntil("The follow-up refresh created files too, so one more must clean them", timeout = 10.seconds) { refreshes.get() == 3 }
    delay(FOLLOW_UP_IS_OVER)
    assertEquals(3, refreshes.get(), "The last refresh left the roots clean, so there is nothing more to refresh")
  }

  @Test
  fun `a refresh outside the scheduler gets a follow-up refresh too`() = withRunningScheduler {
    scheduler.resetBase() // e.g. the refresh on the frame activation
    rootsAreDirty.set(true) // it created files

    waitUntil("The follow-up refresh must take the files that the other refresh left dirty", timeout = 10.seconds) { refreshes.get() == 1 }
  }

  private fun filesBecomeDirty(count: Long) {
    rootsAreDirty.set(true)
    dirtyFilesModCount.addAndGet(count)
  }

  private fun withRunningScheduler(test: suspend () -> Unit): Unit = timeoutRunBlocking(30.seconds) {
    scheduler = DirtyFilesRefreshScheduler(
      dirtyFilesModCount = dirtyFilesModCount::get,
      minDelay = MIN_DELAY,
      maxDelay = MAX_DELAY,
      maxNewFilesAfterBurst = MAX_NEW_FILES_AFTER_BURST,
      pollPeriod = POLL_PERIOD,
      followUpDelay = FOLLOW_UP_DELAY,
    )
    val processingJob = Job(coroutineContext.job)
    // launchProcessing() sets the base, so it must run before the test makes files dirty.
    // The fake refresh does not suspend, and the test shares its thread with the scheduler: so when a test sees the count
    // of refreshes grow, that refresh is over, and the scheduler has reset the base.
    // It does not hold for a test that makes [duringRefresh] suspend
    scheduler.launchProcessing(
      coroutineScope = CoroutineScope(coroutineContext + processingJob),
      canRefresh = { refreshAllowed.get() },
      refresh = {
        // as the real refresh: nothing to do without dirty roots
        if (rootsAreDirty.getAndSet(false)) {
          refreshes.incrementAndGet()
          duringRefresh()
          refreshResult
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