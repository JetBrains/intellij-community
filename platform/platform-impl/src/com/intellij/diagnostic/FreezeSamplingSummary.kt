// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import kotlin.time.Duration

/**
 * What the samples of a freeze cover.
 *
 * Under load, for example during a process stall, the samples are further apart than the sampling interval.
 * Then the sample count times the interval understates the time between the samples, and the report must say so.
 *
 * @param sampleCount the number of samples
 * @param coverage the time from the start of the sampling to the last sample
 * @param largestGap the longest time without a sample, counted from the start of the sampling
 * @param gcTime the GC time of the process over [coverage]
 */
internal class SamplingSummary(
  @JvmField val sampleCount: Int,
  val coverage: Duration,
  val largestGap: Duration,
  val gcTime: Duration,
) {
  companion object {
    /** Summarizes [samples], which follow [start] in time order. */
    fun of(start: SamplePoint, samples: List<SamplePoint>): SamplingSummary {
      var previous = start
      var largestGap = Duration.ZERO
      for (sample in samples) {
        val gap = sample.at - previous.at
        if (gap > largestGap) {
          largestGap = gap
        }
        previous = sample
      }
      return SamplingSummary(samples.size, previous.at - start.at, largestGap, previous.gcTime - start.gcTime)
    }
  }
}

/**
 * Formats the sampling part of a freeze message, for example,
 * `Sampled time: 3200ms (32 samples over 40100ms, largest gap 9000ms), sampling rate: 100ms`.
 * The largest gap is left out while it is at most two sampling intervals.
 */
internal fun formatSampledTime(summary: SamplingSummary, intervalMs: Int): String {
  val result = StringBuilder()
  result.append("Sampled time: ").append(summary.sampleCount.toLong() * intervalMs).append("ms")
  result.append(" (").append(summary.sampleCount).append(" samples over ").append(summary.coverage.inWholeMilliseconds).append("ms")
  val largestGapMs = summary.largestGap.inWholeMilliseconds
  if (largestGapMs > 2L * intervalMs) {
    result.append(", largest gap ").append(largestGapMs).append("ms")
  }
  result.append("), sampling rate: ").append(intervalMs).append("ms")
  return result.toString()
}

/** Formats the process stalls of a freeze message, for example, `process stalls: 2 (7300ms late)`; `null` without stalls. */
internal fun formatProcessStalls(stalls: List<ProcessStall>): String? {
  if (stalls.isEmpty()) {
    return null
  }
  val lateMs = stalls.sumOf { it.late.inWholeMilliseconds }
  return "process stalls: ${stalls.size} (${lateMs}ms late)"
}

/** Formats the GC part of a freeze message, for example, `GC time: 2559ms (6%)`; `null` when the samples cover no time. */
internal fun formatGcTime(summary: SamplingSummary): String? {
  val coverageMs = summary.coverage.inWholeMilliseconds
  if (coverageMs <= 0) {
    return null
  }
  val gcMs = summary.gcTime.inWholeMilliseconds
  return "GC time: ${gcMs}ms (${gcMs * 100 / coverageMs}%)"
}
