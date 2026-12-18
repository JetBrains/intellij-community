// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RetryWithExponentialBackOffTest {
  @Test
  fun test() {
    class AttemptFailure : Exception()
    val attempts = 5
    var actualAttempts = 0
    lateinit var exception: Exception
    try {
      retryWithExponentialBackOff(
        attempts = attempts,
        initialDelayMs = 0,
        backOffFactor = 0,
        backOffJitter = BackOffJitter.Gaussian(0.0),
      ) {
        actualAttempts++
        throw AttemptFailure()
      }
    }
    catch (e: Exception) {
      exception = e
    }
    assert(actualAttempts == attempts) {
      "Expected $attempts attempts, but performed $actualAttempts"
    }
    val exceptions = sequenceOf(exception) + exception.suppressedExceptions
    assert(exceptions.count { it is AttemptFailure } == attempts) {
      "Expected $attempts exceptions, but only ${exceptions.count { it is AttemptFailure }} thrown"
    }
  }

  @Test
  fun `full jitter keeps each delay at or below the capped base delay`() {
    val attempts = 8
    var actualAttempts = 0
    val exception = assertThrows<Exception> {
      retryWithExponentialBackOff(
        attempts = attempts,
        initialDelayMs = 1,
        backOffLimitMs = 8,
        backOffJitter = BackOffJitter.Full,
      ) {
        actualAttempts++
        throw IllegalStateException("failure $it")
      }
    }
    assertEquals(attempts, actualAttempts)
    // an attempt with a zero delay keeps its own exception, without a "retrying in" message
    val delays = exception.suppressedExceptions.map { RETRY_DELAY.find(it.message ?: "")?.groupValues?.get(1)?.toLong() ?: 0 }
    val baseDelays = listOf<Long>(1, 2, 4, 8, 8, 8, 8, 8)
    assertEquals(baseDelays.size, delays.size, "Unexpected delays: $delays")
    for ((index, delay) in delays.withIndex()) {
      assertTrue(delay in 0..baseDelays[index], "Delay $index is $delay, expected 0..${baseDelays[index]}: $delays")
    }
  }

  @Test
  fun `full jitter continues the retries after the delay reaches the limit`() {
    val attempts = 20
    var actualAttempts = 0
    val result = retryWithExponentialBackOff(
      attempts = attempts,
      initialDelayMs = 1,
      backOffLimitMs = 2,
      backOffJitter = BackOffJitter.Full,
    ) {
      actualAttempts++
      if (it < attempts) throw IllegalStateException("failure $it")
      it
    }
    assertEquals(attempts, result)
    assertEquals(attempts, actualAttempts)
  }
}

private val RETRY_DELAY = Regex("retrying in (\\d+)ms")
