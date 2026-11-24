// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.rendering

import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.impl.rendering.MutableIconUpdateFlowBase
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The rate limit of [MutableIconUpdateFlowBase]. The flow of the tests has a manual clock, and a test releases each
 * delayed update by hand, so no assertion depends on real time.
 */
class MutableIconUpdateFlowBaseTest {
  @Test
  fun `delayed updates that wake in the limit are dropped`() = withFlow { flow ->
    flow.triggerUpdate()
    repeat(3) { flow.triggerDelayedUpdate(1) }
    flow.wakes.forEach { flow.release(it) }
    assertEquals(emptyList<Int>(), flow.admitted, "the update of the limit covers the delayed updates")

    flow.advanceMillis(LIMIT_PASSED)
    repeat(2) { flow.triggerDelayedUpdate(1) }
    flow.wakes.drop(3).forEach { flow.release(it) }
    assertEquals(1, flow.admitted.size, "the delayed updates that wake in one limit give one update")
  }

  @Test
  fun `a delayed update does not clear the trailing update`() = withFlow { flow ->
    flow.triggerUpdate()
    flow.triggerUpdate()
    val trailing = flow.wakes.single()
    flow.triggerDelayedUpdate(1)
    flow.release(flow.wakes[1])
    flow.triggerUpdate()
    assertEquals(2, flow.wakes.size, "the trailing update is still scheduled, so no second one is scheduled")

    flow.advanceMillis(LIMIT_PASSED)
    flow.release(trailing)
    assertEquals(listOf(trailing.value), flow.admitted)

    flow.triggerUpdate()
    flow.triggerUpdate()
    assertEquals(3, flow.wakes.size, "after the trailing update, a new limit schedules one new trailing update")
  }

  @Test
  fun `the trailing update waits for the end of the limit`() = withFlow { flow ->
    flow.triggerUpdate()
    flow.triggerUpdate()
    val trailing = flow.wakes.single()
    trailing.gate.complete(Unit)
    delay(5)
    assertTrue(trailing.job.isActive, "the trailing update waits")
    assertEquals(emptyList<Int>(), flow.admitted)

    flow.advanceMillis(LIMIT_PASSED)
    withTimeout(TIMEOUT_MILLIS) { trailing.job.join() }
    assertEquals(listOf(trailing.value), flow.admitted)
  }

  @Test
  fun `an update after the schedule covers the trailing update`() = withFlow { flow ->
    flow.triggerUpdate()
    flow.triggerUpdate()
    val trailing = flow.wakes.single()
    flow.advanceMillis(LIMIT_PASSED)
    flow.triggerDelayedUpdate(1)
    flow.release(flow.wakes[1])
    assertEquals(listOf(flow.wakes[1].value), flow.admitted, "the delayed update takes the new limit")

    flow.release(trailing)
    assertEquals(listOf(flow.wakes[1].value), flow.admitted, "the delayed update covers the trailing update")
    flow.triggerUpdate()
    assertEquals(3, flow.wakes.size, "the trailing update is cleared, so a new one is scheduled")
  }

  private fun withFlow(test: suspend CoroutineScope.(GatedUpdateFlow) -> Unit) = runBlocking {
    val flow = GatedUpdateFlow(this)
    try {
      test(flow)
    }
    finally {
      flow.wakes.forEach { it.job.cancel() }
    }
  }

  /** A delayed update of [GatedUpdateFlow]. It waits for [gate], not for its delay. */
  private class Wake(val value: Int, val gate: CompletableDeferred<Unit>, val job: Job)

  private class GatedUpdateFlow(private val scope: CoroutineScope) : MutableIconUpdateFlowBase() {
    private val clock = AtomicLong(1_000_000_000L)
    val wakes = CopyOnWriteArrayList<Wake>()
    val admitted = CopyOnWriteArrayList<Int>()

    override fun nanoTime(): Long = clock.get()

    fun advanceMillis(millis: Long) {
      clock.addAndGet(millis * 1_000_000L)
    }

    suspend fun release(wake: Wake) {
      wake.gate.complete(Unit)
      withTimeout(TIMEOUT_MILLIS) { wake.job.join() }
    }

    override fun MutableSharedFlow<Int>.emitDelayed(delay: Long, value: Int) {
      val gate = CompletableDeferred<Unit>()
      val job = scope.launch {
        gate.await()
        if (admitDelayedUpdate(value)) {
          admitted += value
          emit(value)
        }
      }
      wakes += Wake(value, gate, job)
    }

    override fun collectDynamic(flow: Flow<IconDescriptor>, handler: (IconDescriptor) -> Unit) = Unit
  }

  private companion object {
    const val LIMIT_PASSED: Long = 17L
    const val TIMEOUT_MILLIS: Long = 5_000L
  }
}
