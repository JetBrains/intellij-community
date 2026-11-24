// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.statistics

import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.service.fus.collectors.CounterUsagesCollector
import com.intellij.openapi.project.Project
import com.intellij.util.ui.EDT
import org.jetbrains.kotlin.analysis.api.platform.KotlinLowMemoryCacheCleanupListener
import org.jetbrains.kotlin.analysis.api.platform.KotlinLowMemoryCacheCleanupListener.WaitOutcome

/**
 * Reports the low-memory cache cleanup of the Kotlin Analysis API to FUS. The cleanup invalidates all analysis caches when the IDE runs low
 * on memory.
 *
 * The events allow us to estimate how often users encounter cleanups and how much time analyses spend blocked by them (see KT-70489).
 */
internal object KotlinLowMemoryCacheCleanupCollector : CounterUsagesCollector() {
    private val GROUP = EventLogGroup("kotlin.analysis.lowMemoryCacheCleanup", 1)

    override fun getGroup(): EventLogGroup = GROUP

    private val invalidationDurationField = EventFields.Long(
        "invalidation_duration_ms",
        "The time taken by the cache invalidation itself.",
    )

    private val isDeferredField = EventFields.Boolean(
        "is_deferred",
        "Whether the cleanup had to wait for ongoing analyses to finish.",
    )

    private val outcomeField = EventFields.Enum<WaitOutcome>(
        "outcome",
        "Why the thread finished waiting: the cleanup was completed, a deadlock was suspected, or the wait was canceled.",
    )

    private val isEdtField = EventFields.Boolean("is_edt", "Whether the waiting thread was the EDT.")

    /**
     * [EventFields.DurationMs] is the time between the cleanup request and its completion.
     */
    private val cleanupCompletedEvent = GROUP.registerEvent(
        "cleanup.completed",
        EventFields.DurationMs,
        invalidationDurationField,
        isDeferredField,
    )

    /**
     * [EventFields.DurationMs] is the time that the thread waited for the cleanup.
     */
    private val waitedForCleanupEvent = GROUP.registerEvent(
        "waited.for.cleanup",
        EventFields.DurationMs,
        outcomeField,
        isEdtField,
    )

    fun logCleanupCompleted(project: Project, requestToCompletionDurationMs: Long, invalidationDurationMs: Long, isDeferred: Boolean) {
        cleanupCompletedEvent.log(project, requestToCompletionDurationMs, invalidationDurationMs, isDeferred)
    }

    fun logWaitedForCleanup(project: Project, waitDurationMs: Long, outcome: WaitOutcome, isEdt: Boolean) {
        waitedForCleanupEvent.log(project, waitDurationMs, outcome, isEdt)
    }
}

/**
 * Forwards the events of the low-memory cache cleanup to [KotlinLowMemoryCacheCleanupCollector].
 *
 * The events are published synchronously on the thread which performed or waited for the cleanup, so this listener can tell whether the
 * waiting thread is the EDT.
 */
internal class KotlinLowMemoryCacheCleanupStatisticsListener(private val project: Project) : KotlinLowMemoryCacheCleanupListener {
    override fun afterCleanup(invalidationDurationMs: Long, requestToCompletionDurationMs: Long, isDeferred: Boolean) {
        KotlinLowMemoryCacheCleanupCollector.logCleanupCompleted(project, requestToCompletionDurationMs, invalidationDurationMs, isDeferred)
    }

    override fun afterWaitingForCleanup(waitDurationMs: Long, outcome: WaitOutcome) {
        KotlinLowMemoryCacheCleanupCollector.logWaitedForCleanup(project, waitDurationMs, outcome, EDT.isCurrentThreadEdt())
    }
}
