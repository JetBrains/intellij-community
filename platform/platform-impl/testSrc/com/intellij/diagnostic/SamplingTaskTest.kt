// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.lang.management.ThreadInfo
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The end of the sampling loop. The freeze reporter stops its profilers there, so the profiler records no longer than the thread dumps.
 * See IJPL-258231.
 */
@TestApplication
internal class SamplingTaskTest {
  private class RecordingTask(
    maxDurationMs: Int,
    coroutineScope: CoroutineScope,
    clock: ProcessClock = SystemClock,
    startLoop: Boolean = true,
    private val firstDump: suspend () -> Unit = {},
  ) : SamplingTask(dumpInterval = 10, maxDurationMs = maxDurationMs, coroutineScope = coroutineScope, clock = clock) {
    val finishedCount = AtomicInteger()
    val samples = CopyOnWriteArrayList<SamplePoint>()

    init {
      if (startLoop) {
        job.start()
      }
    }

    override suspend fun processDumpedThreads(infos: Array<ThreadInfo>, sample: SamplePoint) {
      if (samples.isEmpty()) {
        firstDump()
      }
      samples.add(sample)
    }

    override fun samplingFinished() {
      finishedCount.incrementAndGet()
    }

    suspend fun join() {
      job.join()
    }
  }

  @Test
  fun `a loop that reaches the max duration reports its end once`(): Unit = timeoutRunBlocking {
    val task = RecordingTask(maxDurationMs = 50, coroutineScope = this)
    task.join()
    assertThat(task.finishedCount.get()).isEqualTo(1)

    task.stop()
    assertThat(task.finishedCount.get()).isEqualTo(1)
  }

  @Test
  fun `a loop that is stopped before the max duration does not report its end`(): Unit = timeoutRunBlocking {
    val task = RecordingTask(maxDurationMs = 60_000, coroutineScope = this)
    task.stopAndWait()
    assertThat(task.finishedCount.get()).isEqualTo(0)
  }

  @Test
  fun `each sample carries the clock time of its dump, so a late wake-up shows as a gap`(): Unit = timeoutRunBlocking {
    // the second delay wakes up 90 ms late
    val clock = FakeClock(0, 90)
    val task = RecordingTask(maxDurationMs = 100, coroutineScope = this, clock = clock)
    task.join()

    assertThat(task.samples.map { (it.at - clock.markAt(0)).inWholeMilliseconds }).containsExactly(0L, 10L, 110L)
    assertThat(SamplingSummary.of(task.start, task.samples).largestGap.inWholeMilliseconds).isEqualTo(100L)
  }

  @Test
  fun `stopping a loop that never started does not wait for its first dump`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    Registry.get("performance.watcher.await.first.thread.dump").setValue(true, disposable)
    val task = RecordingTask(maxDurationMs = 60_000, coroutineScope = this, startLoop = false)

    task.stop()

    assertThat(task.samples).isEmpty()
  }

  @Test
  fun `a stop that waits for the first dump returns when the first dump fails`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    Registry.get("performance.watcher.await.first.thread.dump").setValue(true, disposable)
    // the failure of the loop must not fail the test scope
    val scope = CoroutineScope(SupervisorJob() + CoroutineExceptionHandler { _, _ -> })
    val failFirstDump = CompletableDeferred<Unit>()
    val task = RecordingTask(maxDurationMs = 60_000, coroutineScope = scope, firstDump = {
      failFirstDump.await()
      throw IllegalStateException("the first dump failed")
    })
    try {
      val stopper = thread(name = "sampler stopper", isDaemon = true) { task.stop() }
      // stop() waits for the first dump, which is still running
      while (stopper.state != Thread.State.WAITING) {
        delay(1)
      }

      failFirstDump.complete(Unit)

      withContext(Dispatchers.IO) { stopper.join(10_000) }
      assertThat(stopper.isAlive).describedAs("stop() still waits for the failed first dump").isFalse()
      assertThat(task.samples).isEmpty()
    }
    finally {
      scope.cancel()
    }
  }
}
