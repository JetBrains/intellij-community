// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.codeVision

import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.events.ClassEventField
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.eventLog.events.EventId1
import com.intellij.internal.statistic.eventLog.events.EventId3
import com.intellij.internal.statistic.eventLog.events.IntListEventField
import com.intellij.internal.statistic.eventLog.events.VarargEventId
import com.intellij.internal.statistic.service.fus.collectors.CounterUsagesCollector
import com.intellij.lang.Language
import org.jetbrains.annotations.ApiStatus.Internal

@Internal
object CodeVisionFusCollector : CounterUsagesCollector() {
  private val GROUP = EventLogGroup("daemon.code.vision", 5)

  override fun getGroup(): EventLogGroup = GROUP

  internal val HISTOGRAM_FIELD: IntListEventField = EventFields.IntList("histogram")

  internal val PROVIDER_CLASS_FIELD: ClassEventField = EventFields.Class("provider_class")


  internal val HISTOGRAM_BUCKETS: LongArray = longArrayOf(0, 100, 500, 1000, 5000, 10000, 30000, 100000)

  /**
   * histogram buckets are mentioned in [HISTOGRAM_BUCKETS]
   *
   * @see CodeVisionHistogramReporter.reportCodeVisionProviderDuration
   */
  internal val CODE_VISION_DURATION_HISTOGRAM: VarargEventId = GROUP.registerVarargEvent("code.vision.duration",
                                                                                         HISTOGRAM_FIELD,
                                                                                         EventFields.Language,
                                                                                         EventFields.Size,
                                                                                         PROVIDER_CLASS_FIELD)

  /**
   * @see CodeVisionHistogramReporter.reportVcsAnnotationDuration
   */
  internal val VCS_ANNOTATION_CALCULATION_DURATION_HISTOGRAM: EventId3<List<Int>, Language?, Int> = GROUP.registerEvent("vcs.annotation.calculation",
                                                                                                                        EventFields.IntList(
                                                                                                                          "histogram"),
                                                                                                                        EventFields.Language,
                                                                                                                        EventFields.Size)

  enum class Refactorings { Rename, ChangeSignature }

  private val REFACTORING_PERFORMED: EventId1<String> = GROUP.registerEvent("refactoring.performed",
                                                                            EventFields.String("refactoring", Refactorings.entries.map { it.name }))

  internal fun refactoringPerformed(refactoring: Refactorings) {
    REFACTORING_PERFORMED.log(refactoring.name)
  }
}
