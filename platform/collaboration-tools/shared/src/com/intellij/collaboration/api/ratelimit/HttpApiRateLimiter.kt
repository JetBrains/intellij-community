// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.api.ratelimit

import com.intellij.util.io.DigestUtil
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.annotations.ApiStatus
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * Limits the API requests to one server with one token.
 *
 * The host and the port of the request URL identify the server.
 * The scheme only gives the default port.
 * Each token and the requests without a token have limits of their own.
 * The limiter keeps a hash of the token, not the token itself.
 *
 * Three limits apply:
 * * the number of concurrent requests, if the caller gives it;
 * * the budgets of the server.
 *   While a budget is exhausted, the requests that count against it fail without a call to the server.
 * * the pause of the server.
 *   While the pause lasts, all requests to the server with the token fail without a call to the server.
 *
 * The caller reads the response and records the budgets and the pause through [HttpApiRateLimitRecorder].
 * The limiter never sends a failed request again.
 *
 * @param B the type of the budgets
 */
@ApiStatus.Internal
interface HttpApiRateLimiter<B : Any> {
  /**
   * Runs the [request] to the server of the [url] with the [token], or without a token if it is `null`.
   *
   * The [request] fails without a call to the server while the pause lasts or while the [budget] is exhausted.
   * The error comes from the factory of [create].
   * A `null` [budget] means that no budget limits the request.
   * When [maxConcurrentRequests] isn't `null`, no more requests to the server with the token run at the same time.
   */
  suspend fun <T> execute(
    url: URI,
    token: String?,
    budget: B?,
    maxConcurrentRequests: Int?,
    request: suspend HttpApiRateLimitRecorder<B>.() -> T,
  ): T

  companion object {
    /**
     * Creates a limiter with no state.
     * [blockedError] gives the error for a request that fails without a call to the server.
     */
    fun <B : Any> create(blockedError: (HttpApiRateLimitBlock<B>) -> Throwable): HttpApiRateLimiter<B> =
      HttpApiRateLimiterImpl(blockedError)
  }
}

/**
 * The reason why a request fails without a call to the server.
 */
@ApiStatus.Internal
sealed interface HttpApiRateLimitBlock<out B : Any> {
  /**
   * The pause of the server lasts for [timeLeft].
   */
  class Paused(val timeLeft: Duration) : HttpApiRateLimitBlock<Nothing>

  /**
   * The [budget] is exhausted until [until].
   */
  class Exhausted<B : Any>(val budget: B, val until: Instant) : HttpApiRateLimitBlock<B>
}

/**
 * Records the limits that a response reports for the server and the token of a request.
 */
@ApiStatus.Internal
interface HttpApiRateLimitRecorder<in B : Any> {
  /**
   * Pauses all requests to the server with the token for [wait].
   * A longer pause that is in progress stays.
   */
  fun pause(wait: Duration)

  /**
   * Marks the [budget] as exhausted until [resetAt].
   * A later reset that is already known stays.
   *
   * A response with remaining requests doesn't unblock the budget.
   * Such a response arrives late from the window that the block covers, because no new requests go out during the block.
   */
  fun exhaust(budget: B, resetAt: Instant)

  /**
   * Marks the [budget] as exhausted after a rate limit error.
   * The block lasts until [resetAt] if it is in the future, or until the end of the current block, or for [cooldown].
   */
  fun exhaustAfterError(budget: B, resetAt: Instant?, cooldown: Duration)
}

private class HttpApiRateLimiterImpl<B : Any>(
  private val blockedError: (HttpApiRateLimitBlock<B>) -> Throwable,
) : HttpApiRateLimiter<B> {
  private val servers = ConcurrentHashMap<String, ServerState<B>>()

  override suspend fun <T> execute(
    url: URI,
    token: String?,
    budget: B?,
    maxConcurrentRequests: Int?,
    request: suspend HttpApiRateLimitRecorder<B>.() -> T,
  ): T {
    val server = serverState(url, token)
    // a request without a budget fails at once, before it waits for a permit
    server.check(budget)
    if (maxConcurrentRequests == null) {
      return server.request()
    }
    return server.semaphore(maxConcurrentRequests).withPermit {
      // the check runs again, because a response may start a pause or exhaust the budget during the wait for the permit
      server.check(budget)
      server.request()
    }
  }

  private fun ServerState<B>.check(budget: B?) {
    val block = block(budget) ?: return
    throw blockedError(block)
  }

  private fun serverState(url: URI, token: String?): ServerState<B> {
    val tokenKey = token?.let { DigestUtil.sha256Hex(it.toByteArray()) }
    val key = if (tokenKey == null) serverKey(url) else "${serverKey(url)} $tokenKey"
    return servers.computeIfAbsent(key) { ServerState() }
  }

  private fun serverKey(url: URI): String {
    val port = if (url.port != -1) {
      url.port
    }
    else when (url.scheme?.lowercase()) {
      "http" -> 80
      "https" -> 443
      else -> null
    }
    val host = url.host?.lowercase()
    return if (port == null) "$host" else "$host:$port"
  }
}

private class ServerState<B : Any> : HttpApiRateLimitRecorder<B> {
  private val permits = AtomicReference<Permits?>()

  /**
   * The semaphore with [maxConcurrentRequests] permits.
   * A new limit replaces the semaphore.
   * The requests that run or wait keep the old semaphore, so for a short time more requests than the new limit can run.
   */
  fun semaphore(maxConcurrentRequests: Int): Semaphore =
    permits.updateAndGet { if (it?.count == maxConcurrentRequests) it else Permits(maxConcurrentRequests) }!!.semaphore

  /**
   * The time until which each budget has no requests left.
   */
  private val exhaustedUntil = ConcurrentHashMap<B, Instant>()

  /**
   * The end of the pause.
   * The monotonic time source keeps the pause correct when the system clock changes.
   */
  private val pausedUntil = AtomicReference<TimeSource.Monotonic.ValueTimeMark?>()

  /**
   * @return the reason why a request with the [budget] fails without a call to the server, or `null` if it can go
   */
  fun block(budget: B?): HttpApiRateLimitBlock<B>? {
    val pauseEnd = pausedUntil.get()
    if (pauseEnd != null) {
      val timeLeft = -pauseEnd.elapsedNow()
      if (timeLeft.isPositive()) return HttpApiRateLimitBlock.Paused(timeLeft)
    }
    if (budget == null) return null
    val until = exhaustedUntil[budget] ?: return null
    if (Clock.System.now() >= until) return null
    return HttpApiRateLimitBlock.Exhausted(budget, until)
  }

  override fun pause(wait: Duration) {
    val until = TimeSource.Monotonic.markNow() + wait
    pausedUntil.updateAndGet { current -> if (current == null || until > current) until else current }
  }

  override fun exhaust(budget: B, resetAt: Instant) {
    exhaustedUntil.merge(budget, resetAt, ::maxOf)
  }

  override fun exhaustAfterError(budget: B, resetAt: Instant?, cooldown: Duration) {
    val now = Clock.System.now()
    exhaustedUntil.compute(budget) { _, current ->
      resetAt?.takeIf { it > now }
      ?: current?.takeIf { it > now }
      ?: (now + cooldown)
    }
  }
}

/**
 * A semaphore with the [count] of its permits.
 */
private class Permits(val count: Int) {
  val semaphore = Semaphore(count)
}
