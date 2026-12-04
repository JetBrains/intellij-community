// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.diagnostic

import com.intellij.util.indexing.diagnostic.dto.IndexingMetrics
import com.intellij.util.indexing.diagnostic.dto.JsonIndexingActivityDiagnostic
import com.intellij.util.indexing.diagnostic.dto.JsonProcessingSpeed
import com.intellij.util.indexing.diagnostic.dto.JsonProjectDumbIndexingHistory
import com.intellij.util.indexing.diagnostic.dto.getListOfIndexingMetrics
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class IndexingMetricsTest {
  // The two Go runs of one istio indexing (TeamCity build 1148342092): the first run holds the project files, the second one the SDK files.
  private val firstRun = JsonProcessingSpeed(totalBytes = 101_249_258, totalCpuTime = 271_067_919_312)
  private val secondRun = JsonProcessingSpeed(totalBytes = 288_452_951, totalCpuTime = 167_366_199_722)

  @Test
  fun `merged speed of a file type does not depend on the split into runs`() {
    val split = metricsOf(firstRun, secondRun)
    val single = metricsOf(JsonProcessingSpeed(firstRun.totalBytes + secondRun.totalBytes, firstRun.totalCpuTime + secondRun.totalCpuTime))

    assertThat(split.processingSpeedPerFileTypeMerged).containsEntry("Go", 888)
    assertThat(split.processingSpeedPerFileTypeMerged).isEqualTo(single.processingSpeedPerFileTypeMerged)
  }

  @Test
  fun `merged speed of a base language does not depend on the split into runs`() {
    val split = metricsOf(firstRun, secondRun)
    val single = metricsOf(JsonProcessingSpeed(firstRun.totalBytes + secondRun.totalBytes, firstRun.totalCpuTime + secondRun.totalCpuTime))

    assertThat(split.processingSpeedPerBaseLanguageMerged).containsEntry("go", 888)
    assertThat(split.processingSpeedPerBaseLanguageMerged).isEqualTo(single.processingSpeedPerBaseLanguageMerged)
  }

  @Test
  fun `merged speed of one run is the speed of the run`() {
    assertThat(metricsOf(firstRun).processingSpeedPerFileTypeMerged).containsEntry("Go", firstRun.toKiloBytesPerSecond())
  }

  @Test
  fun `worst speed stays the speed of the slowest run`() {
    val metrics = metricsOf(firstRun, secondRun)

    assertThat(metrics.processingSpeedPerFileTypeWorst).containsEntry("Go", 373)
    assertThat(metrics.processingSpeedPerBaseLanguageWorst).containsEntry("go", 373)
  }

  @Test
  fun `both speeds are published under their own names`() {
    val names = metricsOf(firstRun, secondRun).getListOfIndexingMetrics().map { it.name }

    assertThat(names).contains(
      "processingSpeedWorst#Go", "processingSpeedMerged#Go",
      "processingSpeedOfBaseLanguageWorst#go", "processingSpeedOfBaseLanguageMerged#go",
    )
  }

  private fun metricsOf(vararg runs: JsonProcessingSpeed): IndexingMetrics = IndexingMetrics(runs.map { speed ->
    JsonIndexingActivityDiagnostic(projectIndexingActivityHistory = JsonProjectDumbIndexingHistory(
      projectName = "istio",
      totalStatsPerFileType = listOf(JsonProjectDumbIndexingHistory.JsonStatsPerFileType(fileType = "Go", totalProcessingSpeed = speed)),
      totalStatsPerBaseLanguage = listOf(JsonProjectDumbIndexingHistory.JsonStatsPerParentLanguage(language = "go", totalProcessingSpeed = speed)),
    ))
  })
}
