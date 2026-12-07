// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.accessibility

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.soundSignals.SoundSignalIdValidationRule
import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.StatisticsStartupHold
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.eventLog.events.EventId
import com.intellij.internal.statistic.eventLog.events.EventId1
import com.intellij.internal.statistic.eventLog.fus.FeatureUsageLogger
import com.intellij.internal.statistic.service.fus.collectors.CounterUsagesCollector
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Queue
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val LOG = logger<AccessibilityUsageTrackerCollector>()

private val FLUSH_TIMEOUT: Duration = 5.seconds

internal object AccessibilityUsageTrackerCollector : CounterUsagesCollector() {
  override fun getGroup(): EventLogGroup = GROUP

  class CollectStatisticsTask : ProjectActivity {
    override suspend fun execute(project: Project) {
      logRaisedEvents()
    }
  }

  private val raisedEvents: Queue<EventId> = ConcurrentLinkedQueue()
  private val GROUP = EventLogGroup("accessibility", 6)

  @JvmField
  val SCREEN_READER_DETECTED: EventId = GROUP.registerEvent("screen.reader.detected")
  @JvmField
  val SCREEN_READER_SUPPORT_ENABLED: EventId = GROUP.registerEvent("screen.reader.support.enabled")
  @JvmField
  val LINUX_ACCESSIBILITY_SUPPORT_ENABLED: EventId = GROUP.registerEvent("linux.accessibility.support.enabled")
  @JvmField
  val SOUND_SIGNAL_PLAYED: EventId1<String> =
    GROUP.registerEvent("sound.signal.played", EventFields.StringValidatedByCustomRule<SoundSignalIdValidationRule>("signal"))

  @JvmStatic
  fun featureTriggered(feature: EventId) {
    raisedEvents.add(feature)
  }

  /**
   * Logs the raised events and waits until the logger writes them, because the caller restarts the IDE next.
   * The wait has a time limit, so the statistics cannot stop the restart.
   */
  suspend fun flushRaisedEvents() {
    if (!logRaisedEvents()) {
      return
    }

    StatisticsStartupHold.release()
    try {
      val flushed = withTimeoutOrNull(FLUSH_TIMEOUT) {
        FeatureUsageLogger.getInstance().flush().await()
        true
      }
      if (flushed == null) {
        LOG.warn("The flush of the accessibility usage events did not finish in $FLUSH_TIMEOUT")
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.warn("Failed to flush accessibility usage events", e)
    }
  }

  private fun logRaisedEvents(): Boolean {
    var logged = false
    while (true) {
      val feature = raisedEvents.poll() ?: return logged
      feature.log()
      logged = true
    }
  }
}
