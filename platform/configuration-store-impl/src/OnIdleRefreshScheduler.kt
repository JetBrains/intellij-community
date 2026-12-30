// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.vfs.newvfs.monitoring.VfsUsageCollector.logBackgroundRefresh
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** The shortest sleep between two checks: the idle period can be 0 */
private val MIN_CHECK_PERIOD = 250.milliseconds

/**
 * When the user is idle for [idlePeriod], the scheduler refreshes _all_ that is dirty, and repeats the refresh not more often than
 * once per [idlePeriod].
 *
 * It is for the IDEs where [DirtyFilesRefreshScheduler] is disabled: that scheduler does not wait for an idle user.
 */
internal class OnIdleRefreshScheduler(private val idlePeriod: Duration) {
  @Volatile
  private var lastUserActivity = TimeSource.Monotonic.markNow()

  /** The time when the last attempt to refresh ended: the next attempt waits [idlePeriod] after it */
  private var lastRefreshAttempt = TimeSource.Monotonic.markNow()

  /** # of refreshes during the idle period (i.e, since the last user activity) */
  private val refreshesDuringIdlePeriod = AtomicInteger()

  /** `true` if the gate was open for a refresh during the idle period: FUS gets only such idle periods */
  private val refreshAllowed = AtomicBoolean()

  /**
   * @param userActivity emits on each user activity -- used to detect idle periods
   * @param canRefresh the gate: `false` skips the refresh until the next attempt.
   *   It can suspend for long, e.g. until the projects are configured
   * @param refresh refreshes all local roots if any of them is dirty, and returns after the refresh ends.
   *   Its result tells if there was actually a refresh
   */
  fun launchProcessing(
    coroutineScope: CoroutineScope,
    userActivity: Flow<*>,
    canRefresh: suspend () -> Boolean,
    refresh: suspend () -> RefreshResult,
  ) {
    LOG.info("VFS on-idle refresh scheduler started: idlePeriod=$idlePeriod")

    lastUserActivity = TimeSource.Monotonic.markNow()
    //maintain lastUserActivity timestamp:
    coroutineScope.launch(CoroutineName("refresh on idle: maintain lastUserActivity timestamp")) {
      userActivity.collect {
        val idlePeriodDuration = lastUserActivity.elapsedNow()
        lastUserActivity = TimeSource.Monotonic.markNow()
        if (idlePeriodDuration > idlePeriod && refreshAllowed.getAndSet(false)) {
          //end of an idle window: log FUS
          val idleRefreshPeriod = (idlePeriodDuration - idlePeriod).inWholeMilliseconds
          logBackgroundRefresh(idleRefreshPeriod, refreshesDuringIdlePeriod.getAndSet(0), 0)
        }
      }
    }

    coroutineScope.launch(CoroutineName("refresh on idle")) {
      while (true) {
        // sleep until the refresh can start
        delay(timeToNextAttempt().coerceAtLeast(MIN_CHECK_PERIOD))
        if (timeToNextAttempt() > Duration.ZERO) {
          continue // the user was active during the sleep
        }
        try {
          refreshIfAllowed(canRefresh, refresh)
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          // a failed refresh must not stop the scheduler
          LOG.warn("VFS refresh failed (on idle)", e)
        }
        finally {
          // Count the idle interval from the end of the attempt, not from its start: the gate can wait for long (e.g. for the
          // project configuration), and a refresh can be long too. Otherwise the next refresh starts right after such an attempt,
          // and a constant flow of changes makes the refresh continuous.
          // In 'finally': an attempt that starts no refresh, or fails, must not run again on each check
          lastRefreshAttempt = TimeSource.Monotonic.markNow()
        }
      }
    }
  }

  /** @return not positive if the user is idle long enough, so it is time for the refresh */
  private fun timeToNextAttempt(): Duration = idlePeriod - minOf(lastUserActivity.elapsedNow(), lastRefreshAttempt.elapsedNow())

  private suspend fun refreshIfAllowed(canRefresh: suspend () -> Boolean, refresh: suspend () -> RefreshResult) {
    if (!canRefresh()) {
      LOG.trace { "VFS on-idle refresh skipped: the gate is closed" }
      return
    }
    refreshAllowed.set(true)

    val idleDuration = lastUserActivity.elapsedNow() // before the refresh: the user can end the idle period during it
    val refreshStarted = TimeSource.Monotonic.markNow()
    val result = refresh()
    if (result != RefreshResult.NOT_NEEDED) {
      refreshesDuringIdlePeriod.incrementAndGet()
    }
    LOG.debug { "VFS on-idle refresh finished: idle=$idleDuration, result=$result, took=${refreshStarted.elapsedNow()}" }
  }

  companion object {
    private val LOG = logger<OnIdleRefreshScheduler>()
  }
}
