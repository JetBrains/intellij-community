// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.util.SystemProperties.getLongProperty
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// The values are a first guess: tune them with the debug log of the scheduler.
// The file watcher delivers dirty paths to the VFS once per second, so the real latency ~= `delay + (1 sec + poll period)/2`
private val DEFAULT_STEPS = listOf(
  //each changed file makes dirty all its parents up to the root, so a single changed file creates ~5-10 pending dirty files
  // => 20 pending dirty files is really just a few changed files + all their parents
  DirtyFilesRefreshStep(maxPending = 20, delay = 200.milliseconds),
  DirtyFilesRefreshStep(maxPending = 500, delay = 1.seconds),
  DirtyFilesRefreshStep(maxPending = 10_000, delay = 5.seconds),
)

private val DEFAULT_POLL_PERIOD = getLongProperty("vfs.refresh.on.dirty.files.polling.period.ms", 250).milliseconds

/**
 * Initiates an async refresh soon after files become dirty, so the VFS does not wait for a frame activation
 * or for an idle period. To detect new dirty files the scheduler polls [dirtyFilesModCount].
 *
 * Scheduler tries to refresh small # of dirty files ASAP, while refresh of larger batches could be more delayed.
 * So, the more dirty files are pending for refresh, the longer the scheduler waits before initiate a refresh
 * (see [delayLadderSteps]) => a burst of changes becomes one refresh.
 * Above the last step scheduler doesn't start refresh at all: refreshing of too many dirty files could be too
 * intrusive to do in parallel with user activity -- large batches of dirty files are better to be refreshed by
 * other triggers (e.g. [SaveAndSyncHandlerImpl.IdleBackgroundRefreshController]). The scheduler starts again
 * after the next [resetBase].
 *
 * @param dirtyFilesModCount see [com.intellij.openapi.vfs.newvfs.ManagingFS.getDirtyFilesModCount]
 * @param delayLadderSteps in ascending order of [DirtyFilesRefreshStep.maxPending]
 */
internal class DirtyFilesRefreshScheduler(
  private val dirtyFilesModCount: () -> Long,
  private val delayLadderSteps: List<DirtyFilesRefreshStep> = DEFAULT_STEPS,
  private val pollPeriod: Duration = DEFAULT_POLL_PERIOD,
) {
  init {
    require(delayLadderSteps.isNotEmpty()) { "steps must not be empty" }
    require(delayLadderSteps.zipWithNext().all { (a, b) -> a.maxPending < b.maxPending }) { "steps must be in ascending order of maxPending: $delayLadderSteps" }
  }

  private val baseDirtyFilesModCount = AtomicLong()

  /** The reason of the last skipped refresh: the poll comes to the same reason again and again, and must log it one time */
  private var lastSkipReason: String? = null

  /**
   * To be called before each other refresh of all local roots: that refresh takes all the pending files.
   * The scheduler calls it after its own refresh, see the comment there
   */
  fun resetBase() {
    baseDirtyFilesModCount.set(dirtyFilesModCount())
  }

  /**
   * @param refreshRejectReason the gate: a non-null reason skips the refresh, and the pending files wait for the next poll
   * @param refresh refreshes all local roots, and returns after the refresh ends
   */
  fun launchProcessing(coroutineScope: CoroutineScope, refreshRejectReason: () -> String?, refresh: suspend () -> Unit) {
    //Calculate # dirty files to process (and use the delay ladder) is useless on a first turn: we should process them
    // all anyway => reset the base. Cost: the first early refresh scans many files, so it can be quite long
    resetBase()
    coroutineScope.launch(CoroutineName("refresh on dirty files polling")) {
      while (true) {
        delay(pollPeriod)
        try {
          processPendingFiles(refreshRejectReason, refresh)
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          // a failed refresh must not stop the scheduler
          LOG.warn("VFS refresh failed (dirty files)", e)
        }
      }
    }
  }

  private suspend fun processPendingFiles(refreshRejectReason: () -> String?, refresh: suspend () -> Unit) {
    var waited = Duration.ZERO
    var pending: Long
    // Wait as long as the step of the pending files says. The files that become dirty during the wait can move it to
    // a longer step, but not forever: above the last step the scheduler gives up
    while (true) {
      pending = pendingFiles()
      if (pending == 0L) {
        lastSkipReason = null
        return // nothing became dirty, or another refresh took the files
      }
      val step = delayLadderSteps.firstOrNull { pending <= it.maxPending }
      if (step == null) {
        logSkipped("too many pending files, the regular refresh must take them", pending)
        return
      }
      val toWait = step.delay - waited
      if (toWait <= Duration.ZERO) {
        break
      }
      delay(toWait)
      waited += toWait
    }

    val rejectReason = refreshRejectReason()
    if (rejectReason != null) {
      logSkipped(rejectReason, pending)
      return
    }

    lastSkipReason = null
    LOG.debug { "VFS refresh started (dirty files): pending=$pending, waited=$waited" }
    val started = TimeSource.Monotonic.markNow()
    try {
      refresh()
    }
    finally {
      // Reset after the refresh, not before it. It leaves a window: the scheduler does not notice a file that becomes dirty
      // during the refresh, after the scan passed it. Such a file waits for the next dirty file, or for a regular refresh.
      // The alternative is worse, because a refresh makes files dirty itself: each file that its events create, each file
      // that the scan skips (see RefreshWorker.forceMarkDirty()), and the paths that it takes from the file watcher at its start.
      // So with the reset before the refresh, each refresh starts the next one. A file that each scan skips makes it endless.
      // The reset is in 'finally' for the same reason: a refresh that always fails must not start again on each poll
      resetBase()
    }
    LOG.debug { "VFS refresh finished (dirty files): pending=$pending, took=${started.elapsedNow()}" }
  }

  private fun logSkipped(reason: String, pending: Long) {
    if (reason != lastSkipReason) {
      lastSkipReason = reason
      LOG.debug { "VFS refresh skipped (dirty files): $reason, pending=$pending" }
    }
  }

  private fun pendingFiles(): Long {
    // the base first: a concurrent resetBase() between the two reads must not make the difference negative
    val base = baseDirtyFilesModCount.get()
    val count = dirtyFilesModCount()
    if (count >= base) {
      return count - base
    }
    // the count starts again when the VFS reconnects, so the base is from the previous VFS
    baseDirtyFilesModCount.compareAndSet(base, 0)
    return count
  }

  companion object {
    private val LOG = logger<DirtyFilesRefreshScheduler>()
  }
}

/** An early refresh waits [delay] while at most [maxPending] files are pending */
internal data class DirtyFilesRefreshStep(val maxPending: Long, val delay: Duration)
