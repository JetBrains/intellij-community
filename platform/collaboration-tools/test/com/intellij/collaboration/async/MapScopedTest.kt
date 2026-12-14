// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.async

import app.cash.turbine.Turbine
import app.cash.turbine.test
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class MapScopedTest {
  @Test
  fun `mapScoped emits the result for each value`() = timeoutRunBlocking {
    val state = MutableStateFlow(1)
    state.mapScoped { it * 10 }.test {
      assertEquals(10, awaitItem())
      state.value = 2
      assertEquals(20, awaitItem())
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `mapScoped completes when the source completes`() = timeoutRunBlocking {
    flowOf(1).mapScoped { it * 10 }.test {
      assertEquals(10, awaitItem())
      awaitComplete()
    }
  }

  @Test
  fun `mapScoped drops a result that a busy downstream did not receive before the next value`() = timeoutRunBlocking {
    val state = MutableStateFlow(1)
    val mapped = Turbine<Int>()
    val downstreamGate = CompletableDeferred<Unit>()
    state.mapScoped { mapped.add(it); it * 10 }.onEach { if (it == 10) downstreamGate.await() }.test {
      assertEquals(1, mapped.awaitItem())
      state.value = 2
      assertEquals(2, mapped.awaitItem())
      state.value = 3
      assertEquals(3, mapped.awaitItem())
      downstreamGate.complete(Unit)
      assertEquals(10, awaitItem())
      assertEquals(30, awaitItem())
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `mapScoped maps the current value of a state flow before an undispatched start returns`() = timeoutRunBlocking {
    val log = mutableListOf<String>()
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      MutableStateFlow(1).mapScoped { it * 10 }.collect { log.add("value $it") }
    }
    log.add("caller")
    job.cancel()

    assertEquals(listOf("value 10", "caller"), log)
  }

  @Test
  fun `mapScoped cancels the scope of the previous value before it maps the next value`() = timeoutRunBlocking {
    val log = Turbine<String>()
    val state = MutableStateFlow(1)
    state.mapScoped { value -> logScope(log, value) }.test {
      assertEquals("map 1", log.awaitItem())
      state.value = 2
      assertEquals("cancel 1", log.awaitItem())
      assertEquals("map 2", log.awaitItem())
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `mapScoped cancels the scope of the last value when the collection is cancelled`() = timeoutRunBlocking {
    val log = Turbine<String>()
    MutableStateFlow(1).mapScoped { value -> logScope(log, value) }.test {
      assertEquals("map 1", log.awaitItem())
      cancelAndIgnoreRemainingEvents()
    }
    assertEquals("cancel 1", log.awaitItem())
  }

  @Test
  fun `mapScoped fails when a child of the value scope fails`() = timeoutRunBlocking {
    MutableStateFlow(1).mapScoped {
      launch { throw TestFailure() }
    }.test {
      assertIs<TestFailure>(awaitError())
    }
  }

  @Test
  fun `supervised mapScoped keeps the value scope when a child fails`() = timeoutRunBlocking {
    val log = Turbine<String>()
    val state = MutableStateFlow(1)
    state.mapScoped(supervisor = true) { value ->
      logScope(log, value)
      launch(CoroutineExceptionHandler { _, e -> log.add("failure $value: ${e::class.simpleName}") }) {
        throw TestFailure()
      }
      value
    }.test {
      assertEquals(1, awaitItem())
      assertEquals("map 1", log.awaitItem())
      assertEquals("failure 1: TestFailure", log.awaitItem())
      state.value = 2
      assertEquals(2, awaitItem())
      assertEquals("cancel 1", log.awaitItem())
      assertEquals("map 2", log.awaitItem())
      assertEquals("failure 2: TestFailure", log.awaitItem())
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `mapNullableScoped maps null to null without calling the mapper`() = timeoutRunBlocking {
    val state = MutableStateFlow<Int?>(null)
    val mapped = Turbine<Int>()
    state.mapNullableScoped { mapped.add(it); it * 10 }.test {
      assertNull(awaitItem())
      mapped.expectNoEvents()
      state.value = 1
      assertEquals(10, awaitItem())
      assertEquals(1, mapped.awaitItem())
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `collectScoped cancels the block of the previous value before it runs the block for the next value`() =
    timeoutRunBlockingWithBackgroundScope { backgroundScope ->
      val log = Turbine<String>()
      val state = MutableStateFlow(1)
      backgroundScope.launch {
        state.collectScoped { value ->
          log.add("block $value")
          try {
            awaitCancellation()
          }
          finally {
            log.add("cancel $value")
          }
        }
      }
      assertEquals("block 1", log.awaitItem())
      state.value = 2
      assertEquals("cancel 1", log.awaitItem())
      assertEquals("block 2", log.awaitItem())
    }

  @Test
  fun `collectScoped completes when the source completes and the last block returns`() = timeoutRunBlocking {
    val log = mutableListOf<String>()
    flowOf(1).collectScoped { value ->
      yield()
      log.add("block $value")
    }

    assertEquals(listOf("block 1"), log)
  }

  private fun CoroutineScope.logScope(log: Turbine<String>, value: Int) {
    launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        awaitCancellation()
      }
      finally {
        log.add("cancel $value")
      }
    }
    log.add("map $value")
  }

  private class TestFailure : RuntimeException()
}
