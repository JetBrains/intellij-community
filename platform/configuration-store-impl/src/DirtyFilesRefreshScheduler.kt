// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.vfs.newvfs.monitoring.VfsUsageCollector.logAutoRefresh
import com.intellij.util.SystemProperties.getLongProperty
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// The values come from experiments with VfsRefreshLatencyBenchmarkTest
// BEWARE: delays here should be > LocalFileSystemImpl.FILE_WATCHER_POLLING_PERIOD_MS: the algorithm here implicitly
// assumes that dirty file marks are +/- continuous process, while changes polling in LocalFileSystemImpl is actually
// discrete. This discreteness doesn't mean much until its granularity < delays here, but if FILE_WATCHER_POLLING_PERIOD_MS
// is larger than these delays => it ruins the idea of algo: deliver small bursts of changes very quickly.
// The average latency of a small change ~= `min delay + (FILE_WATCHER_POLLING_PERIOD_MS + poll period)/2` + the refresh itself,
// with default values it is ~375 ms + (refresh). A burst waits longer.
private val DEFAULT_MIN_DELAY = getLongProperty("vfs.refresh.on.dirty.files.min.delay.ms", 200).milliseconds
//MAYBE RC: 1600ms? it increases (FS->VFS) latency for larger bursts (roughly: 90%-ile [1.5-2 -> 3-3.5]sec), but reduces refreshes count ~1.5x
private val DEFAULT_MAX_DELAY = getLongProperty("vfs.refresh.on.dirty.files.max.delay.ms", 800).milliseconds

//each changed file makes dirty all its parents up to the root, so a single changed file creates ~5-10 pending dirty files
// => 50 pending dirty files is really just a few changed files + all their parents
// (on macOS even fewer: the file watcher reports a directory, so all its cached children become dirty)
private const val DEFAULT_MAX_NEW_FILES_AFTER_BURST = 50L

private val DEFAULT_POLL_PERIOD = getLongProperty("vfs.refresh.on.dirty.files.polling.period.ms", 250).milliseconds

private val DEFAULT_FOLLOW_UP_DELAY = 1.seconds

/** How often the auto-refresh statistics are reported to FUS */
private val AUTO_REFRESH_STATS_REPORT_PERIOD = 10.minutes

/**
 * Initiates an async refresh soon after files become dirty. To detect new dirty files the scheduler polls [dirtyFilesModCount].
 *
 * Main idea: scheduler tries to refresh a few dirty files ASAP, while a burst of changes could be refreshed with significant
 * delay, ideally -- after the burst is finished. So the scheduler waits [minDelay], and if many ([maxNewFilesAfterBurst]) new
 * files become dirty => it waits again, each time twice as long, up to [maxDelay] (~exponential backoff). The refresh starts
 * when the burst is over, or after the delay of [maxDelay] anyway => an endless stream of changes still gets regular refreshes.
 *
 * Follow-up refresh: a refresh can leave dirty files, e.g. each file that it creates in the VFS is dirty, together with all its parents.
 * The next change of a file that is already dirty does not change [dirtyFilesModCount], so the scheduler can't notice it => when
 * [followUpDelay] passes after the last refresh without new dirty files, the scheduler refreshes once more, if the roots are still dirty.
 *
 * @param dirtyFilesModCount see [com.intellij.openapi.vfs.newvfs.ManagingFS.getDirtyFilesModCount]
 * @param maxNewFilesAfterBurst the burst is over if <= this number of files become dirty during a delay
 * @param followUpDelay from the end of the last refresh to the follow-up refresh
 */
internal class DirtyFilesRefreshScheduler(
  private val dirtyFilesModCount: () -> Long,
  private val minDelay: Duration = DEFAULT_MIN_DELAY,
  private val maxDelay: Duration = DEFAULT_MAX_DELAY,
  private val maxNewFilesAfterBurst: Long = DEFAULT_MAX_NEW_FILES_AFTER_BURST,
  private val pollPeriod: Duration = DEFAULT_POLL_PERIOD,
  private val followUpDelay: Duration = DEFAULT_FOLLOW_UP_DELAY,
) {
  init {
    require(minDelay > Duration.ZERO && minDelay <= maxDelay) { "the min delay must be positive, and at most the max delay: minDelay=$minDelay, maxDelay=$maxDelay" }
  }

  private val baseDirtyFilesModCount = AtomicLong()

  /** When the follow-up refresh can start. `null`: it is not needed */
  @Volatile
  private var followUpTime: TimeMark? = null

  /** Auto-refresh statistics since the last FUS report. Only the polling coroutine uses it */
  private var dirtyFilesRefreshStats = DirtyFilesRefreshStats()

  /**
   * To be called before each other refresh of all local roots: that refresh takes all the pending files, but it can need a follow-up.
   * The scheduler calls it after its own refresh, see the comment there
   */
  fun resetBase() {
    baseDirtyFilesModCount.set(dirtyFilesModCount())
    scheduleFollowUp()
  }

  private fun scheduleFollowUp() {
    followUpTime = TimeSource.Monotonic.markNow() + followUpDelay
  }

  /**
   * @param canRefresh the gate: `false` skips the refresh, and the pending files wait for the next poll.
   *   It can suspend for long, e.g. until the projects are configured
   * @param refresh refreshes all local roots if any of them is dirty, and returns after the refresh ends.
   *   Its result tells if there was actually a refresh, and if the refresh changed the VFS
   */
  fun launchProcessing(
    coroutineScope: CoroutineScope,
    canRefresh: suspend () -> Boolean,
    refresh: suspend () -> RefreshResult,
  ) {
    resetBase() // the files that are already dirty are not pending: the follow-up refresh takes them
    LOG.info("VFS refresh scheduler started: delay: [$minDelay .. $maxDelay], pollPeriod=$pollPeriod")

    coroutineScope.launch(CoroutineName("refresh on dirty files polling")) {
      while (true) {
        delay(pollPeriod)
        try {
          processPendingFiles(canRefresh, refresh)
          reportAutoRefreshStatsToFUSIfDue()
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          // a failed refresh must not stop the scheduler
          LOG.warn("VFS refresh failed (dirty files)", e)
        }
      }
    }
  }

  private fun reportAutoRefreshStatsToFUSIfDue() {
    val stats = dirtyFilesRefreshStats
    val period = stats.periodStarted.elapsedNow()
    if (period < AUTO_REFRESH_STATS_REPORT_PERIOD) {
      return
    }
    // Report also if there were no refreshes: it shows that files rarely change outside the IDE
    logAutoRefresh(period.inWholeMilliseconds, stats.refreshes, stats.refreshesChanged, stats.totalMs, stats.maxMs)
    dirtyFilesRefreshStats = DirtyFilesRefreshStats()
  }

  private suspend fun processPendingFiles(
    canRefresh: suspend () -> Boolean,
    refresh: suspend () -> RefreshResult,
  ) {
    val pollStarted = TimeSource.Monotonic.markNow()
    if (awaitDirtyFilesDelay()) {
      refreshIfAllowed(isFollowUp = false, pollStarted, canRefresh, refresh)
    }
    else if (followUpTime?.hasPassedNow() == true) {
      // Why one more refresh is needed: files could stay dirty after the last one, and the scheduler is blind to the changes of such files,
      // because it only notices clean->dirty transitions. E.g.:
      // 1. A refresh finds a new file 'dir/A'. The scan cleans 'dir', but then the VFS creates 'A' as dirty, and that makes 'dir' (and all
      //    its parents) dirty again.
      // 2. 'dir/B' appears on disk, or 'A' changes. 'dir' and 'A' are already dirty => the count does not change => no refresh, and the
      //    change stays invisible until something else becomes dirty.
      // The follow-up refresh makes 'A' and 'dir' clean, so the next change is noticed again.
      // It also takes the files that became dirty during the last refresh, after the scan passed them (see refreshIfAllowed())
      refreshIfAllowed(isFollowUp = true, pollStarted, canRefresh, refresh)
    }
  }

  /** @param pollStarted the start of the poll that found the dirty files: for logging */
  private suspend fun refreshIfAllowed(
    isFollowUp: Boolean,
    pollStarted: TimeMark,
    canRefresh: suspend () -> Boolean,
    refresh: suspend () -> RefreshResult,
  ) {
    if (!canRefresh()) {
      LOG.trace { "VFS refresh skipped: the gate is closed, pending=${estimatePendingDirtyFiles()}" }
      return
    }

    // Read the values _before_ the refresh: the refresh resets the pending count
    val pendingDirtyFiles = estimatePendingDirtyFiles()
    val waited = pollStarted.elapsedNow() // the delays + the wait in the gate
    val refreshStarted = TimeSource.Monotonic.markNow()
    val result = try {
      refresh()
    }
    finally {
      // Reset after the refresh, not before it. It leaves a window: the scheduler does not notice a file that becomes dirty
      // during the refresh, after the scan passed it. Such a file waits for the next dirty file, or for the follow-up refresh.
      // The alternative is worse, because a refresh makes files dirty itself: each file that its events create, each file
      // that the scan skips (see RefreshWorker.forceMarkDirty()), and the paths that it takes from the file watcher at its start.
      // So with the reset before the refresh, each refresh starts the next one. A file that each scan skips makes it endless.
      // The reset is in 'finally' for the same reason: a refresh that always fails must not start again on each poll
      resetBase()
      followUpTime = null // a follow-up refresh that always fails must not repeat
    }
    val refreshDuration = refreshStarted.elapsedNow()
    // A follow-up refresh repeats only if it changed the VFS: it could create files, and they are dirty again. Otherwise the files that
    // are still dirty are those that a refresh can't clean, and the repetition would be endless
    if (!isFollowUp || result == RefreshResult.CHANGED) {
      scheduleFollowUp()
    }
    if (result != RefreshResult.NOT_NEEDED) {
      dirtyFilesRefreshStats = dirtyFilesRefreshStats.withRefresh(
        changed = (result == RefreshResult.CHANGED), durationMs = refreshDuration.inWholeMilliseconds
      )
    }

    LOG.debug {
      "VFS refresh finished: isFollowUp=$isFollowUp, pending=$pendingDirtyFiles, waited=$waited, result=$result, took=$refreshDuration"
    }
  }

  /** @return `true` if there are pending files, and it is time to refresh them: i.e. the burst of changes is over, or the max wait is elapsed */
  private suspend fun awaitDirtyFilesDelay(): Boolean {
    var pendingBeforeDelay = 0L // so the first delay counts also the files that were pending before it
    var refreshDelay = minDelay
    while (estimatePendingDirtyFiles() > 0) {
      delay(refreshDelay)
      val pendingDirtyFiles = estimatePendingDirtyFiles()
      val newPendingDirtyFilesArrived = pendingDirtyFiles - pendingBeforeDelay
      val burstIsOver = (newPendingDirtyFilesArrived <= maxNewFilesAfterBurst)
      if (burstIsOver || refreshDelay >= maxDelay) {
        return pendingDirtyFiles > 0 // another refresh could take the files during the delay
      }
      pendingBeforeDelay = pendingDirtyFiles
      refreshDelay = minOf(refreshDelay * 2, maxDelay)
    }
    return false // nothing became dirty, or another refresh took the files
  }

  /**
   * @return an _estimation_ of # of dirty files pending for refresh:
   *   - can be too high: a refresh that does not call [resetBase] (i.e. a regular refresh outside this class -- a VCS update, MCP,
   *     a scoped refresh) cleans the dirty files, but they still count. The cost is only an unnecessary attempt to refresh, and it
   *     resets the base. Possible fix: count dirty->clean transitions in VFS too
   *   - can be too low: a change of a file that is already dirty does not count, e.g. VFS loads and creates each file dirty.
   *     If nothing else becomes dirty, such a change waits for the follow-up refresh
   */
  private fun estimatePendingDirtyFiles(): Long {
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

/** The result of a refresh that [DirtyFilesRefreshScheduler] or [OnIdleRefreshScheduler] starts */
internal enum class RefreshResult {
  /** There was no refresh, e.g. there were no dirty roots */
  NOT_NEEDED,

  /** The refresh found no changes on the disk */
  NOT_CHANGED,

  /** The VFS changed during the refresh. It is an upper estimate: each concurrent write to the VFS counts, not only the refresh */
  CHANGED,
}

/** Refreshes on dirty files, accumulated for FUS */
private data class DirtyFilesRefreshStats(
  /** The stats are for the period from this moment until the report */
  val periodStarted: TimeMark = TimeSource.Monotonic.markNow(),
  val refreshes: Int = 0,
  val refreshesChanged: Int = 0,
  val totalMs: Long = 0,
  val maxMs: Long = 0,
) {
  fun withRefresh(changed: Boolean, durationMs: Long): DirtyFilesRefreshStats = copy(
    refreshes = refreshes + 1,
    refreshesChanged = if (changed) refreshesChanged + 1 else refreshesChanged,
    totalMs = totalMs + durationMs,
    maxMs = maxOf(maxMs, durationMs),
  )
}
