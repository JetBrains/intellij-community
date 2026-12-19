// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.common

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds

class WaitUtilsTest {
  @OptIn(InternalCoroutinesApi::class)
  private class RecordingDelayDispatcher : CoroutineDispatcher(), Delay {
    val delaysMs = mutableListOf<Long>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
      block.run()
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
      delaysMs += timeMillis
      with(continuation) { resumeUndispatched(Unit) }
    }
  }

  @Test
  fun `waitUntil uses stepped backoff and caps at 50 ms`() {
    val dispatcher = RecordingDelayDispatcher()
    var polls = 0
    runBlocking(dispatcher) {
      waitUntil(timeout = 500.milliseconds) {
        ++polls == 8
      }
    }
    assertEquals(listOf(1L, 2L, 5L, 10L, 25L, 50L, 50L), dispatcher.delaysMs)
  }

  @Test
  fun `waitUntil with lazy message uses stepped backoff and caps at 50 ms`() {
    val dispatcher = RecordingDelayDispatcher()
    var polls = 0
    var messageEvaluated = false
    runBlocking(dispatcher) {
      waitUntil(
        message = {
          messageEvaluated = true
          "unexpected timeout"
        },
        timeout = 500.milliseconds,
      ) {
        ++polls == 8
      }
    }
    assertEquals(listOf(1L, 2L, 5L, 10L, 25L, 50L, 50L), dispatcher.delaysMs)
    assertEquals(false, messageEvaluated)
  }

  @Test
  fun `waitUntil with lazy message reports message on timeout`() {
    val error = assertThrows(AssertionError::class.java) {
      runBlocking {
        waitUntil(message = { "never became true" }, timeout = 1.milliseconds) {
          false
        }
      }
    }
    assertTrue(error.message.orEmpty().contains("never became true"))
  }

  @Test
  fun `waitUntilAssertSucceeds uses stepped backoff and returns once assertions pass`() {
    val dispatcher = RecordingDelayDispatcher()
    var polls = 0
    runBlocking(dispatcher) {
      waitUntilAssertSucceeds(timeout = 500.milliseconds) {
        if (++polls < 7) {
          throw AssertionError("not ready yet")
        }
      }
    }
    assertEquals(listOf(1L, 2L, 5L, 10L, 25L, 50L), dispatcher.delaysMs)
  }

  @Test
  fun `waitUntilAssertSucceedsBlocking retries until block returns`() {
    var attempts = 0
    val result = waitUntilAssertSucceedsBlocking(timeout = 500.milliseconds) {
      attempts++
      if (attempts < 4) {
        throw AssertionError("attempt $attempts")
      }
      "ok"
    }
    assertEquals("ok", result)
    assertEquals(4, attempts)
  }
}
