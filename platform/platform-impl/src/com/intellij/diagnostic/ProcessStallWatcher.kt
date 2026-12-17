// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.openapi.diagnostic.logger
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

private val LOG = logger<ProcessStallWatcher>()

/**
 * One coroutine that delays [sliceMs] and checks how long the delay took.
 *
 * A late wake-up is a process stall: a JVM pause, a host overload, or a `SIGSTOP`.
 * Every [slicesPerTick] delays the watcher sums the lateness. When the sum reaches [reportThresholdMs], it logs one warning.
 *
 * A late wake-up of this coroutine alone, for example under host CPU contention, also counts as a stall, by design.
 * The coroutine is the canary for the whole process.
 *
 * @param sliceMs the duration of one delay in milliseconds
 * @param slicesPerTick the number of delays in one tick
 * @param reportThresholdMs the summed lateness in one tick, in milliseconds, that triggers the warning
 * @param clock the time sources; tests replace it with a fake clock to simulate a stall
 * @param warn writes the process stall warning; tests replace it to capture the message
 */
internal class ProcessStallWatcher(
  private val sliceMs: Long = 250,
  private val slicesPerTick: Int = 4,
  reportThresholdMs: Long = 1000,
  private val clock: ProcessClock = SystemClock,
  private val warn: (String) -> Unit = { LOG.warn(it) },
) {
  private val reportThresholdNs = TimeUnit.MILLISECONDS.toNanos(reportThresholdMs)

  private var lastGcTime = clock.gcTime()

  /** The last reported stalls, oldest first, so that a freeze report can name the stalls during the freeze. */
  private val recentStalls = ArrayDeque<ProcessStall>()

  /** Runs the ticks until the caller cancels the coroutine. The caller selects the dispatcher. */
  suspend fun run() {
    LOG.debug("process stall watcher started")
    try {
      while (true) {
        tick()
      }
    }
    finally {
      LOG.debug("process stall watcher stopped")
    }
  }

  /** One tick: [slicesPerTick] delays, then at most one warning. Called by [run]; visible for tests. */
  internal suspend fun tick() {
    var lateInTickNs = 0L
    repeat(slicesPerTick) {
      val start = clock.now()
      clock.delay(sliceMs.milliseconds)
      val lateNs = (clock.now() - start).inWholeNanoseconds - TimeUnit.MILLISECONDS.toNanos(sliceMs)
      lateInTickNs += lateNs.coerceAtLeast(0)
    }

    val gcTime = clock.gcTime()
    val gcDelta = gcTime - lastGcTime
    lastGcTime = gcTime

    if (lateInTickNs >= reportThresholdNs) {
      val stall = ProcessStall(clock.now(), lateInTickNs.nanoseconds, gcDelta)
      synchronized(recentStalls) {
        if (recentStalls.size == MAX_RECENT_STALLS) {
          recentStalls.removeFirst()
        }
        recentStalls.addLast(stall)
      }
      val lateMs = TimeUnit.NANOSECONDS.toMillis(lateInTickNs)
      warn("Process stall: the watcher woke up $lateMs ms late " +
           "over the last ${sliceMs * slicesPerTick} ms of requested delay " +
           "(GC time: ${gcDelta.inWholeMilliseconds} ms, system load average: ${systemLoadAverage()})")
    }
  }

  /** The reported stalls whose tick ended between [from] and [to], both included. */
  fun stallsBetween(from: ComparableTimeMark, to: ComparableTimeMark): List<ProcessStall> {
    return synchronized(recentStalls) { recentStalls.filter { it.reportedAt in from..to } }
  }
}

/**
 * A process stall that [ProcessStallWatcher] reported.
 *
 * @param reportedAt the end of the watcher tick that saw the stall
 * @param late the summed lateness of the watcher in that tick
 * @param gcTime the GC time of the process in that tick
 */
internal class ProcessStall(@JvmField val reportedAt: ComparableTimeMark, val late: Duration, val gcTime: Duration)

private const val MAX_RECENT_STALLS = 64

private fun systemLoadAverage(): String {
  val loadAverage = ManagementFactory.getOperatingSystemMXBean().systemLoadAverage
  return if (loadAverage < 0) "n/a" else String.format("%.2f", loadAverage)
}
