// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import java.nio.file.Path
import kotlin.time.ComparableTimeMark

/**
 * One detected UI freeze. The platform passes the same instance to every [FreezeListener] call about this freeze,
 * so a listener can keep the data of overlapping freezes apart.
 *
 * Equality is identity.
 *
 * @param id a number unique within the IDE session
 * @param reportDir the folder that collects the freeze data while the freeze lasts;
 * [FreezeListener.uiFreezeRecorded] receives the final folder separately
 * @param startedAt the start of the frozen EDT event
 */
@Internal
class FreezeSession(val id: Long, val reportDir: Path, val startedAt: ComparableTimeMark) {
  override fun toString(): String = "FreezeSession(#$id, $reportDir)"
}

/**
 * Plugins must use [com.intellij.openapi.diagnostic.ErrorReportSink] instead.
 */
@Internal
interface FreezeListener {
  /**
   * Invoked when the EDT has been unresponsive for the freeze threshold. The data folder is [FreezeSession.reportDir].
   * Freezes may overlap: a new freeze may start before an older one is recorded.
   */
  suspend fun uiFreezeStarted(freeze: FreezeSession, coroutineScope: CoroutineScope) {
  }

  /**
   * Invoked after the UI has become responsive again following a [uiFreezeStarted] event.
   * The data folder is still [FreezeSession.reportDir]; the final folder is provided in [uiFreezeRecorded].
   *
   * @param durationMs freeze duration in milliseconds
   */
  suspend fun uiFreezeFinished(freeze: FreezeSession, durationMs: Long) {}

  /**
   * Invoked after the UI has become responsive again and all data is saved into the final report folder location
   *
   * @param durationMs freeze duration in milliseconds
   * @param reportDir  the final folder where all freeze report data is collected
   */
  suspend fun uiFreezeRecorded(freeze: FreezeSession, durationMs: Long, reportDir: Path?) {}

  /**
   * Invoked instead of [uiFreezeFinished] and [uiFreezeRecorded] when the platform drops [freeze] without a report,
   * for example, because a plugin is unloaded during the freeze. A listener must release the data of the freeze.
   */
  suspend fun uiFreezeAbandoned(freeze: FreezeSession) {}

  /**
   * Invoked on each UI response sampled every `performance.watcher.sampling.interval.ms` set in the Registry.
   * Executed not in EDT.
   */
  suspend fun uiResponded(uiLagData: UiLagData) {}

  data class UiLagData(
    /**
     * Time between scheduling a UI event and executing it, in milliseconds
     */
    val latencyMs: Long,
    /**
     * Whether the freeze popup ('$ProductName' is not responding) was shown during the UI response.
     * The appearance of this popup means that the UI was frozen due to processing of the Read-Write lock.
     */
    val wasFreezePopupShown: Boolean,
  )

  /**
   * Invoked after thread state has been dumped to a file during [freeze].
   * It may arrive after [uiFreezeFinished], but always before [uiFreezeRecorded].
   */
  suspend fun dumpedThreads(freeze: FreezeSession, toFile: Path, dump: ThreadDump) {}
}

@Deprecated("Use ErrorReportSink instead. Not called by the platform anymore.")
@ApiStatus.ScheduledForRemoval
internal interface PerformanceListener {
  fun uiFreezeStarted(reportDir: Path, coroutineScope: CoroutineScope) {}
  fun uiFreezeFinished(durationMs: Long, reportDir: Path?) {}
  fun uiFreezeRecorded(durationMs: Long, reportDir: Path?) {}

  @Deprecated("Use uiResponded(latencyMs: Long, wasFreezePopupShown: Boolean)", ReplaceWith("uiResponded(latencyMs, false)"))
  fun uiResponded(latencyMs: Long) {
  }

  fun uiResponded(uiLagData: UiLagData) {
    @Suppress("DEPRECATION")
    uiResponded(uiLagData.latencyMs)
  }

  data class UiLagData(
    /**
     * Time between scheduling a UI event and executing it, in milliseconds
     */
    val latencyMs: Long,
    /**
     * Whether the freeze popup ('$ProductName' is not responding) was shown during the UI response.
     * The appearance of this popup means that the UI was frozen due to processing of the Read-Write lock.
     */
    val wasFreezePopupShown: Boolean,
  )

  fun dumpedThreads(toFile: Path, dump: ThreadDump) {}
}