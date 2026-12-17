// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

/**
 * The sampling part of a freeze message. Under load the samples are further apart than the sampling interval,
 * and the message must show the time the samples cover.
 */
internal class FreezeSamplingSummaryTest {
  private val origin = TestTimeSource().markNow()

  private fun point(atMs: Long, gcMs: Long = 0): SamplePoint = SamplePoint(origin + atMs.milliseconds, gcMs.milliseconds)

  @Test
  fun `a summary measures the coverage and the largest gap from the start of the sampling`() {
    val summary = SamplingSummary.of(point(0), listOf(point(100), point(200), point(9200), point(9300)))

    assertThat(summary.sampleCount).isEqualTo(4)
    assertThat(summary.coverage).isEqualTo(9300.milliseconds)
    assertThat(summary.largestGap).isEqualTo(9000.milliseconds)
  }

  @Test
  fun `a stalled sampling shows its coverage, its largest gap, and the GC share of the covered time`() {
    // 32 samples over 40 s, as in a freeze report taken during a process stall
    val samples = (1..32).map { point(atMs = it * 1250L, gcMs = 1000 + it * 80L) }
    val summary = SamplingSummary.of(point(0, gcMs = 1000), samples)

    assertThat(formatSampledTime(summary, intervalMs = 100))
      .isEqualTo("Sampled time: 3200ms (32 samples over 40000ms, largest gap 1250ms), sampling rate: 100ms")
    assertThat(formatGcTime(summary)).isEqualTo("GC time: 2560ms (6%)")
  }

  @Test
  fun `regular samples show no gap`() {
    val summary = SamplingSummary.of(point(0), (1..5).map { point(it * 100L) })

    assertThat(formatSampledTime(summary, intervalMs = 100))
      .isEqualTo("Sampled time: 500ms (5 samples over 500ms), sampling rate: 100ms")
  }

  @Test
  fun `samples that cover no time show no GC share`() {
    val summary = SamplingSummary.of(point(0), emptyList())

    assertThat(formatSampledTime(summary, intervalMs = 100)).isEqualTo("Sampled time: 0ms (0 samples over 0ms), sampling rate: 100ms")
    assertThat(formatGcTime(summary)).isNull()
  }

  @Test
  fun `process stalls show their count and summed lateness`() {
    val stalls = listOf(ProcessStall(point(2000).at, 1200.milliseconds, 300.milliseconds),
                        ProcessStall(point(9000).at, 6100.milliseconds, 0.milliseconds))

    assertThat(formatProcessStalls(stalls)).isEqualTo("process stalls: 2 (7300ms late)")
    assertThat(formatProcessStalls(emptyList())).isNull()
  }
}
