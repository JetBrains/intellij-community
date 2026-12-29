// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.vfs.newvfs.monitoring.VfsUsageCollector.logAutoRefresh
import com.intellij.openapi.vfs.newvfs.monitoring.VfsUsageCollector.logBackgroundRefresh
import com.intellij.util.SystemProperties.getLongProperty
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// The values are a first guess: tune them with the debug log of the scheduler.
// The file watcher delivers dirty paths to the VFS once per second, so the real latency ~= `delay + (1 sec + poll period)/2`
internal val DEFAULT_REFRESH_DELAYS = listOf(
  //each changed file makes dirty all its parents up to the root, so a single changed file creates ~5-10 pending dirty files
  // => 20 pending dirty files is really just a few changed files + all their parents
  RefreshDelay(maxPending = 20, delay = 200.milliseconds),
  RefreshDelay(maxPending = 500, delay = 1.seconds),
  RefreshDelay(maxPending = 10_000, delay = 5.seconds),
)

private val DEFAULT_POLL_PERIOD = getLongProperty("vfs.refresh.on.dirty.files.polling.period.ms", 250).milliseconds

/** How often the auto-refresh statistics are reported to FUS */
private val AUTO_REFRESH_STATS_REPORT_PERIOD = 10.minutes

/**
 * Initiates an async refresh soon after files become dirty. To detect new dirty files the scheduler polls [dirtyFilesModCount].
 *
 * Main idea is: scheduler tries to refresh small # of dirty files ASAP, while refresh of larger batches could be
 * more delayed -- and even larger batches are only refreshed then user is idle, to not interrupt user activity with WA.
 * So, the more dirty files are pending for refresh, the longer the scheduler waits before initiate a refresh (see
 * [refreshDelaysLadder]) => a burst of changes becomes one refresh.
 * Above the max [refreshDelaysLadder] step scheduler doesn't initiate a refresh at all: refreshing of too many dirty
 * files could be too intrusive to do in parallel with user activity, so the large batches of dirty files are waiting
 * to be refreshed during idle periods.
 *
 * 'On idle' refresh: when the user is idle for [idlePeriodToFullRefresh], the scheduler refreshes _all_ that is dirty,
 * and repeats the refresh not more often than once per [idlePeriodToFullRefresh]. This on-idle refresh refreshes all
 * that the ladder leaves: large batches, the dirty files was skipped by a closed gate, etc.
 *
 * @param dirtyFilesModCount see [com.intellij.openapi.vfs.newvfs.ManagingFS.getDirtyFilesModCount]
 * @param refreshDelaysLadder in ascending order of [RefreshDelay.maxPending]. Empty: only the on-idle refresh works, auto-refresh is effectively disabled
 * @param idlePeriodToFullRefresh `null`: disable on-idle refresh
 */
internal class DirtyFilesRefreshScheduler(
  private val dirtyFilesModCount: () -> Long,
  private val refreshDelaysLadder: List<RefreshDelay> = DEFAULT_REFRESH_DELAYS,
  private val idlePeriodToFullRefresh: Duration? = null,
  private val pollPeriod: Duration = DEFAULT_POLL_PERIOD,
) {
  init {
    require(refreshDelaysLadder.isNotEmpty() || idlePeriodToFullRefresh != null) { "no refresh delays and no idle period: there is nothing to schedule" }
    require(refreshDelaysLadder.zipWithNext().all { (a, b) -> a.maxPending < b.maxPending }) { "refresh delays must be in ascending order of maxPending: $refreshDelaysLadder" }
  }

  private val baseDirtyFilesModCount = AtomicLong()

  @Volatile
  private var lastUserActivity = TimeSource.Monotonic.markNow()

  /** The time when the last attempt of the on-idle refresh ended: the next attempt waits [idlePeriodToFullRefresh] after it */
  private var lastIdleRefreshAttempt = TimeSource.Monotonic.markNow()

  /** # of refreshes during the idle period (i.e, since the last user activity) */
  private val refreshesDuringIdlePeriod = AtomicInteger()

  /** `true` if the gate was open for an on-idle refresh during the idle period: FUS gets only such idle periods */
  private val idleRefreshAllowed = AtomicBoolean()

  /** Auto-refresh statistics since the last FUS report. Only the polling coroutine uses it */
  private var dirtyFilesRefreshStats = DirtyFilesRefreshStats()

  /**
   * To be called before each other refresh of all local roots: that refresh takes all the pending files.
   * The scheduler calls it after its own refresh, see the comment there
   */
  fun resetBase() {
    baseDirtyFilesModCount.set(dirtyFilesModCount())
  }

  /**
   * @param userActivity emits on each user activity -- used to detect idle periods
   * @param canRefresh the gate: `false` skips the refresh, and the pending files wait for the next poll.
   *   It can suspend for long, e.g. until the projects are configured
   * @param refresh refreshes all local roots if any of them is dirty, and returns after the refresh ends.
   *   Its result tells if there was actually a refresh, and if the refresh changed the VFS
   */
  fun launchProcessing(
    coroutineScope: CoroutineScope,
    userActivity: Flow<*>,
    canRefresh: suspend () -> Boolean,
    refresh: suspend () -> RefreshResult,
  ) {
    resetBase()
    LOG.info("VFS refresh scheduler started: delaysLadder=$refreshDelaysLadder, idlePeriodToFullRefresh=$idlePeriodToFullRefresh, pollPeriod=$pollPeriod")

    lastUserActivity = TimeSource.Monotonic.markNow()
    if (idlePeriodToFullRefresh != null) {
      //maintain lastUserActivity timestamp:
      coroutineScope.launch(CoroutineName("refresh on idle: maintain lastUserActivity timestamp")) {
        userActivity.collect {
          val idlePeriodDuration = lastUserActivity.elapsedNow()
          lastUserActivity = TimeSource.Monotonic.markNow()
          if (idlePeriodDuration > idlePeriodToFullRefresh && idleRefreshAllowed.getAndSet(false)) {
            //end of an idle window: log FUS
            val idleRefreshPeriod = (idlePeriodDuration - idlePeriodToFullRefresh).inWholeMilliseconds
            logBackgroundRefresh(idleRefreshPeriod, refreshesDuringIdlePeriod.getAndSet(0), 0)
          }
        }
      }
    }

    coroutineScope.launch(CoroutineName("refresh on dirty files polling")) {
      while (true) {
        delay(pollDelay())
        try {
          processPendingFiles(canRefresh, refresh)
          reportAutoRefreshStatsIfDue()
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          // a failed refresh must not stop the scheduler
          LOG.warn("VFS refresh failed (dirty files)", e)
        }
      }
    }
  }

  private fun reportAutoRefreshStatsIfDue() {
    val stats = dirtyFilesRefreshStats
    val period = stats.periodStarted.elapsedNow()
    if (refreshDelaysLadder.isEmpty() || period < AUTO_REFRESH_STATS_REPORT_PERIOD) {
      return
    }
    // Report also if there were no refreshes: it shows that files rarely change outside the IDE
    logAutoRefresh(period.inWholeMilliseconds, stats.refreshes, stats.refreshesChanged, stats.totalMs, stats.maxMs)
    dirtyFilesRefreshStats = DirtyFilesRefreshStats()
  }

  private fun pollDelay(): Duration {
    if (idlePeriodToFullRefresh == null || refreshDelaysLadder.isNotEmpty()) {
      return pollPeriod
    }
    // Only the on-idle refresh: it does not need the count of dirty files, so the poll sleeps until that refresh can start
    return maxOf(
      pollPeriod,
      idlePeriodToFullRefresh - lastUserActivity.elapsedNow(),
      idlePeriodToFullRefresh - lastIdleRefreshAttempt.elapsedNow()
    )
  }

  private suspend fun processPendingFiles(
    canRefresh: suspend () -> Boolean,
    refresh: suspend () -> RefreshResult,
  ) {
    val pollStarted = TimeSource.Monotonic.markNow()
    val trigger = when {
      awaitDirtyFilesDelay() -> RefreshTrigger.DIRTY_FILES
      isIdleRefreshDue() -> RefreshTrigger.IDLE
      else -> return
    }
    try {
      refreshIfAllowed(trigger, pollStarted, canRefresh, refresh)
    }
    finally {
      if (trigger == RefreshTrigger.IDLE) {
        // Count the idle interval from the end of the attempt, not from its start: the gate can wait for long (e.g. for the
        // project configuration), and a refresh can be long too. Otherwise the next refresh starts right after such an attempt,
        // and a constant flow of changes makes the refresh continuous.
        // In 'finally': an attempt that starts no refresh, or fails, must not run again on each poll
        lastIdleRefreshAttempt = TimeSource.Monotonic.markNow()
      }
    }
  }

  /** @param pollStarted the start of the poll that found the [trigger]: for logging */
  private suspend fun refreshIfAllowed(
    trigger: RefreshTrigger,
    pollStarted: TimeMark,
    canRefresh: suspend () -> Boolean,
    refresh: suspend () -> RefreshResult,
  ) {
    if (!canRefresh()) {
      LOG.trace { "VFS refresh skipped: the gate is closed, trigger=$trigger, pending=${pendingFiles()}" }
      return
    }
    if (trigger == RefreshTrigger.IDLE) {
      idleRefreshAllowed.set(true)
    }

    // Read the values before the refresh: the refresh resets the pending count, and the user can end the idle period during it
    val pending = pendingFiles()
    val waited = pollStarted.elapsedNow() // the delay of the ladder + the wait in the gate
    val idleDuration = lastUserActivity.elapsedNow()
    val refreshStarted = TimeSource.Monotonic.markNow()
    val result = try {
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
    val refreshDuration = refreshStarted.elapsedNow()
    if (result != RefreshResult.NOT_NEEDED) {
      when (trigger) {
        RefreshTrigger.IDLE -> refreshesDuringIdlePeriod.incrementAndGet()
        RefreshTrigger.DIRTY_FILES -> dirtyFilesRefreshStats = dirtyFilesRefreshStats.withRefresh(
          changed = (result == RefreshResult.CHANGED), durationMs = refreshDuration.inWholeMilliseconds
        )
      }
    }

    LOG.debug {
      "VFS refresh finished: trigger=$trigger, pending=$pending, waited=$waited, idle=$idleDuration, result=$result, took=$refreshDuration"
    }
  }

  /** @return `true` if the pending files waited as long as the delay for their count says, so it is time to refresh them */
  private suspend fun awaitDirtyFilesDelay(): Boolean {
    if (refreshDelaysLadder.isEmpty()) {
      return false
    }
    var waited = Duration.ZERO
    // Wait as long as the delay for the count of pending files says. The files that become dirty during the wait can
    // move it to a longer delay, but not forever: above the max delay of the ladder the scheduler gives up
    while (true) {
      val pending = pendingFiles()
      if (pending == 0L) {
        return false // nothing became dirty, or another refresh took the files
      }
      val refreshDelay = refreshDelaysLadder.firstOrNull { pending <= it.maxPending }
      if (refreshDelay == null) {
        //FIXME RC: this state is sticky: the scheduler can stay in this state for long, and the early refresh is effectively disabled
        //  all that time:
        //  1. The count of pending files only grows => a refresh that does not call resetBase() (i.e. a regular refresh outside
        //     this class -- a VCS update, MCP, a scoped refresh) cleans the dirty files, but pending count stays above the ladder
        //     although the roots are clean.
        //  2. Even with a exact pending count: a new small change in an important config file may wait for a long time together
        //     with the large batch of unimportant file changes
        //  Only the on-idle refresh or a frame activation ends this state, but user activity could delay the on-idle refresh
        //  for many minutes.
        //  Possible fix: count dirty->clean transitions in VFS too => 'pending dirty files' count could be calculated exactly
        //  then, not just estimated from above with (dirtyFilesModCount-base)
        LOG.trace { "VFS refresh skipped: too many pending files, the on-idle refresh or the regular refresh must take them, pending=$pending" }
        return false
      }
      val toWait = refreshDelay.delay - waited
      if (toWait <= Duration.ZERO) {
        return true
      }
      delay(toWait)
      waited += toWait
    }
  }

  /** @return `true` if the user is idle long enough, so it is time for the on-idle refresh */
  private fun isIdleRefreshDue(): Boolean {
    if (idlePeriodToFullRefresh == null) {
      return false
    }
    return lastUserActivity.elapsedNow() >= idlePeriodToFullRefresh && lastIdleRefreshAttempt.elapsedNow() >= idlePeriodToFullRefresh
  }

  /** What initiates a refresh of the scheduler */
  private enum class RefreshTrigger { DIRTY_FILES, IDLE }

  /** @return an estimation of # of dirty files pending for refresh */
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

/** The result of a refresh that [DirtyFilesRefreshScheduler] starts */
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

/** An early refresh waits [delay] while at most [maxPending] files are pending */
internal data class RefreshDelay(val maxPending: Long, val delay: Duration)
