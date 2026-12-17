// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.openapi.util.registry.Registry
import com.intellij.util.io.blockingDispatcher
import com.sun.management.OperatingSystemMXBean
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.lang.management.ManagementFactory
import java.lang.management.ThreadInfo
import java.util.concurrent.CountDownLatch
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(DelicateCoroutinesApi::class)
internal abstract class SamplingTask(
  @JvmField internal val dumpInterval: Int,
  private val maxDurationMs: Int,
  coroutineScope: CoroutineScope,
  private val clock: ProcessClock = SystemClock,
) {
  protected val job: Job
  private val firstThreadDumpCompleted = CountDownLatch(1)

  /** The start of the task, before its first sample. */
  val start: SamplePoint = SamplePoint(clock.now(), clock.gcTime())

  @Volatile
  private var lastSample: SamplePoint? = null
  val processCpuLoad: Double = (ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean).processCpuLoad

  /** From the task start to the start of the last sample, in milliseconds. */
  val totalTime: Long
    get() = lastSample?.let { (it.at - start.at).inWholeMilliseconds } ?: 0

  /** The GC time from the task start to the start of the last sample, in milliseconds. */
  val gcTime: Long
    get() = lastSample?.let { (it.gcTime - start.gcTime).inWholeMilliseconds } ?: 0

  init {
    // lazy start to avoid race with inheritor's constructors
    job = coroutineScope.launch(CoroutineName("freeze dumper") + blockingDispatcher, start = CoroutineStart.LAZY) {
      dumpThreadsLoop()
    }
    // a loop that fails or is canceled before its first dump must not keep a waiting stop() forever
    job.invokeOnCompletion { firstThreadDumpCompleted.countDown() }
  }

  private suspend fun dumpThreadsLoop() {
    val delayDuration = dumpInterval.milliseconds
    while (true) {
      dumpThreads()
      firstThreadDumpCompleted.countDown()
      if (totalTime + dumpInterval > maxDurationMs) {
        samplingFinished()
        break
      }
      clock.delay(delayDuration)
    }
  }

  /** Runs once on the sampling coroutine when the loop reaches `maxDurationMs`. It does not run when [stop] cancels the loop first. */
  protected open fun samplingFinished() {}

  private suspend fun dumpThreads() {
    val sample = SamplePoint(clock.now(), clock.gcTime())
    lastSample = sample

    val infos = ThreadDumper.getThreadInfos(THREAD_MX_BEAN, false)

    processDumpedThreads(infos, sample)
  }

  /** @param sample the moment of [infos]; under load, the samples are further apart than [dumpInterval] */
  abstract suspend fun processDumpedThreads(infos: Array<ThreadInfo>, sample: SamplePoint)

  open fun stop() {
    if (shouldAwaitFirstThreadDump()) {
      firstThreadDumpCompleted.await()
    }
    job.cancel()
  }

  @Suppress("BlockingMethodInNonBlockingContext")
  open suspend fun stopAndWait() {
    if (shouldAwaitFirstThreadDump()) {
      firstThreadDumpCompleted.await()
    }
    job.cancelAndJoin()
  }

  /**
   * The subclasses start the loop in their constructors, so the job is supposed to be started by now; skip waiting if it is not.
   * A job that was never started takes no first dump, and only the cancellation after the wait would complete it.
   * A job that is done has already counted the first dump down.
   */
  private fun shouldAwaitFirstThreadDump(): Boolean = job.isActive && Registry.`is`("performance.watcher.await.first.thread.dump")
}

/** A moment of a [SamplingTask]: the point of the monotonic clock and the total GC time of the process. */
internal class SamplePoint(@JvmField val at: ComparableTimeMark, val gcTime: Duration)

private val THREAD_MX_BEAN = ManagementFactory.getThreadMXBean()
private val GC_MX_BEANS = ManagementFactory.getGarbageCollectorMXBeans()

internal fun currentGcTime(): Long = GC_MX_BEANS.sumOf { it.collectionTime }