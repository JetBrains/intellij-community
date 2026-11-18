// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.api.ratelimit

import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.net.URI
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val URL = "https://example.com"
private const val TOKEN = "token"
private const val OTHER_TOKEN = "other-token"

class HttpApiRateLimiterTest {
  private val limiter = HttpApiRateLimiter.create { BlockedException(it) }
  private var requests = 0

  @Test
  fun `two paths on one host share the state`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    send("$URL/api/a", budget = Budget.A) { exhaust(Budget.A, until) }

    assertThat(exhaustedUntil(url = "$URL/api/b", budget = Budget.A)).isEqualTo(until)
  }

  @Test
  fun `another port, host or token and no token each have their own state`(): Unit = timeoutRunBlocking {
    send(budget = Budget.A) { exhaust(Budget.A, Clock.System.now() + 1.hours) }

    assertThat(blockOf(url = "$URL:8443", budget = Budget.A)).isNull()
    assertThat(blockOf(url = "https://other.example.com", budget = Budget.A)).isNull()
    assertThat(blockOf(token = OTHER_TOKEN, budget = Budget.A)).isNull()
    assertThat(blockOf(token = null, budget = Budget.A)).isNull()
  }

  @Test
  fun `the default port of the scheme and the case of the host give the same state`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    send(url = "http://example.com", budget = Budget.A) { exhaust(Budget.A, until) }

    // http without a port is the state of port 80
    assertThat(exhaustedUntil(url = "http://EXAMPLE.com:80", budget = Budget.A)).isEqualTo(until)
    // https without a port is the state of port 443, not of port 80
    assertThat(blockOf(url = "https://example.com", budget = Budget.A)).isNull()

    send(url = "https://example.com", budget = Budget.A) { exhaust(Budget.A, until) }

    // https without a port is the state of port 443
    assertThat(exhaustedUntil(url = "https://Example.COM:443", budget = Budget.A)).isEqualTo(until)
  }

  @Test
  fun `an explicit port gives the same state whatever the scheme`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    send(url = "http://example.com:443", budget = Budget.A) { exhaust(Budget.A, until) }

    assertThat(exhaustedUntil(url = "https://example.com", budget = Budget.A)).isEqualTo(until)
    assertThat(blockOf(url = "http://example.com", budget = Budget.A)).isNull()
  }

  @Test
  fun `a scheme without a default port has a state of its own`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    send(url = "custom://example.com", budget = Budget.A) { exhaust(Budget.A, until) }

    assertThat(exhaustedUntil(url = "custom://example.com", budget = Budget.A)).isEqualTo(until)
    assertThat(blockOf(url = "custom://example.com:443", budget = Budget.A)).isNull()
    assertThat(blockOf(url = "https://example.com", budget = Budget.A)).isNull()
  }

  /**
   * A pause applies to the server and the token, not to one budget.
   * The limiter checks the pause before the budget, so a request without a budget is blocked too.
   * Only GitHub pauses, after a secondary rate limit error. GitLab records only budgets.
   */
  @Test
  fun `a pause blocks the requests of all budgets and without a budget`(): Unit = timeoutRunBlocking {
    send(budget = Budget.A) { pause(1.hours) }

    for (budget in listOf(Budget.A, Budget.B, null)) {
      assertThat(pauseTimeLeft(budget = budget)).isBetween(59.minutes, 1.hours)
    }
  }

  @Test
  fun `the requests run again after the pause`(): Unit = timeoutRunBlocking {
    send(budget = Budget.A) { pause(200.milliseconds) }
    assertThat(pauseTimeLeft(budget = Budget.A)).isGreaterThan(Duration.ZERO)

    delay(300.milliseconds)

    assertThat(blockOf(budget = Budget.A)).isNull()
  }

  @Test
  fun `a shorter pause doesn't shorten a longer one`(): Unit = timeoutRunBlocking {
    send(token = TOKEN, budget = Budget.A) {
      pause(1.hours)
      pause(1.minutes)
    }
    send(token = OTHER_TOKEN, budget = Budget.A) {
      pause(1.minutes)
      pause(1.hours)
    }

    assertThat(pauseTimeLeft(token = TOKEN, budget = Budget.A)).isBetween(59.minutes, 1.hours)
    assertThat(pauseTimeLeft(token = OTHER_TOKEN, budget = Budget.A)).isBetween(59.minutes, 1.hours)
  }

  @Test
  fun `an exhausted budget blocks only its own requests`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    send(budget = Budget.A) { exhaust(Budget.A, until) }

    assertThat(exhaustedUntil(budget = Budget.A)).isEqualTo(until)
    assertThat(blockOf(budget = Budget.B)).isNull()
    assertThat(blockOf(budget = null)).isNull()
  }

  @Test
  fun `a reset in the past blocks nothing`(): Unit = timeoutRunBlocking {
    send(budget = Budget.A) { exhaust(Budget.A, Clock.System.now() - 1.minutes) }

    assertThat(blockOf(budget = Budget.A)).isNull()
  }

  @Test
  fun `an earlier reset doesn't shorten a later one`(): Unit = timeoutRunBlocking {
    val later = Clock.System.now() + 1.hours
    send(budget = Budget.A) {
      exhaust(Budget.A, later)
      exhaust(Budget.A, later - 30.minutes)
    }

    assertThat(exhaustedUntil(budget = Budget.A)).isEqualTo(later)
  }

  @Test
  fun `a rate limit error blocks the budget until a future reset`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    send(budget = Budget.A) { exhaustAfterError(Budget.A, until, cooldown = 1.minutes) }

    assertThat(exhaustedUntil(budget = Budget.A)).isEqualTo(until)
  }

  @Test
  fun `a rate limit error without a future reset keeps the current block`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    send(budget = Budget.A) {
      exhaust(Budget.A, until)
      exhaustAfterError(Budget.A, Clock.System.now() - 1.minutes, cooldown = 1.minutes)
      exhaustAfterError(Budget.A, resetAt = null, cooldown = 1.minutes)
    }

    assertThat(exhaustedUntil(budget = Budget.A)).isEqualTo(until)
  }

  @Test
  fun `a rate limit error without a reset or a current block blocks the budget for the cooldown`(): Unit = timeoutRunBlocking {
    val before = Clock.System.now()
    send(budget = Budget.A) {
      exhaustAfterError(Budget.A, resetAt = null, cooldown = 1.hours)
      exhaustAfterError(Budget.B, Clock.System.now() - 1.minutes, cooldown = 1.hours)
    }
    val after = Clock.System.now()

    assertThat(exhaustedUntil(budget = Budget.A)).isBetween(before + 1.hours, after + 1.hours)
    assertThat(exhaustedUntil(budget = Budget.B)).isBetween(before + 1.hours, after + 1.hours)
  }

  @Test
  fun `a rate limit error with a future reset replaces a later block`(): Unit = timeoutRunBlocking {
    val later = Clock.System.now() + 1.hours
    val sooner = later - 30.minutes
    send(budget = Budget.A) {
      exhaust(Budget.A, later)
      exhaustAfterError(Budget.A, sooner, cooldown = 1.minutes)
    }

    assertThat(exhaustedUntil(budget = Budget.A)).isEqualTo(sooner)
  }

  @Test
  fun `an error of the request reaches the caller and keeps the recorded block`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    val error = IllegalStateException("request failed")

    val thrown = runCatching {
      send(budget = Budget.A) {
        exhaust(Budget.A, until)
        throw error
      }
    }.exceptionOrNull()

    assertThat(thrown).isSameAs(error)
    assertThat(exhaustedUntil(budget = Budget.A)).isEqualTo(until)
  }

  @Test
  fun `a request waits for a permit while the limit of concurrent requests is reached`(): Unit = timeoutRunBlocking {
    val firstStarted = CompletableDeferred<Unit>()
    val firstRelease = CompletableDeferred<Unit>()
    var secondRan = false

    val first = async {
      limiter.execute(URI(URL), TOKEN, Budget.A, maxConcurrentRequests = 1) {
        firstStarted.complete(Unit)
        firstRelease.await()
      }
    }
    firstStarted.await()
    val second = async {
      limiter.execute(URI(URL), TOKEN, Budget.A, maxConcurrentRequests = 1) { secondRan = true }
    }
    repeat(10) { yield() }
    assertThat(secondRan).isFalse()

    firstRelease.complete(Unit)
    first.await()
    second.await()
    assertThat(secondRan).isTrue()
  }

  @Test
  fun `a request that waits for a permit fails when the running request exhausts its budget`(): Unit = timeoutRunBlocking {
    val until = Clock.System.now() + 1.hours
    val firstStarted = CompletableDeferred<Unit>()
    val firstRelease = CompletableDeferred<Unit>()
    var secondRan = false

    val first = async {
      limiter.execute(URI(URL), TOKEN, Budget.A, maxConcurrentRequests = 1) {
        firstStarted.complete(Unit)
        firstRelease.await()
        exhaust(Budget.A, until)
      }
    }
    firstStarted.await()
    val second = async {
      runCatching {
        limiter.execute(URI(URL), TOKEN, Budget.A, maxConcurrentRequests = 1) { secondRan = true }
      }.exceptionOrNull()
    }
    repeat(10) { yield() }

    firstRelease.complete(Unit)
    first.await()
    val error = second.await()
    assertThat(secondRan).isFalse()
    assertThat(error).isInstanceOf(BlockedException::class.java)
    assertThat((error as BlockedException).block).isInstanceOf(HttpApiRateLimitBlock.Exhausted::class.java)
  }

  @Test
  fun `requests without a limit of concurrent requests run at the same time`(): Unit = timeoutRunBlocking {
    val firstStarted = CompletableDeferred<Unit>()
    val secondStarted = CompletableDeferred<Unit>()

    val first = async {
      limiter.execute(URI(URL), TOKEN, Budget.A, maxConcurrentRequests = null) {
        firstStarted.complete(Unit)
        secondStarted.await()
      }
    }
    val second = async {
      limiter.execute(URI(URL), TOKEN, Budget.A, maxConcurrentRequests = null) {
        secondStarted.complete(Unit)
        firstStarted.await()
      }
    }

    first.await()
    second.await()
  }

  private suspend fun send(
    url: String = URL,
    token: String? = TOKEN,
    budget: Budget?,
    record: HttpApiRateLimitRecorder<Budget>.() -> Unit = {},
  ) {
    limiter.execute(URI(url), token, budget, maxConcurrentRequests = null) {
      requests++
      record()
    }
  }

  /**
   * Sends a request and gets the reason why it failed without a call to the server, or `null` if it ran.
   */
  private suspend fun blockOf(url: String = URL, token: String? = TOKEN, budget: Budget?): HttpApiRateLimitBlock<Budget>? {
    val before = requests
    val error = runCatching { send(url, token, budget) }.exceptionOrNull()
    if (error == null) {
      assertThat(requests).isEqualTo(before + 1)
      return null
    }
    assertThat(error).isInstanceOf(BlockedException::class.java)
    assertThat(requests).isEqualTo(before)
    return (error as BlockedException).block
  }

  private suspend fun exhaustedUntil(url: String = URL, token: String? = TOKEN, budget: Budget): Instant =
    when (val block = blockOf(url, token, budget)) {
      is HttpApiRateLimitBlock.Exhausted -> {
        assertThat(block.budget).isEqualTo(budget)
        block.until
      }
      is HttpApiRateLimitBlock.Paused -> fail("The request is paused, not exhausted")
      null -> fail("The request ran")
    }

  private suspend fun pauseTimeLeft(token: String? = TOKEN, budget: Budget?): Duration =
    when (val block = blockOf(token = token, budget = budget)) {
      is HttpApiRateLimitBlock.Paused -> block.timeLeft
      is HttpApiRateLimitBlock.Exhausted -> fail("The budget ${block.budget} is exhausted, not paused")
      null -> fail("The request ran")
    }

  private enum class Budget { A, B }

  private class BlockedException(val block: HttpApiRateLimitBlock<Budget>) : Exception()
}
