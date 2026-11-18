// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.api

import com.intellij.collaboration.api.ratelimit.HttpApiRateLimitBlock
import com.intellij.collaboration.api.ratelimit.HttpApiRateLimitRecorder
import com.intellij.collaboration.api.ratelimit.HttpApiRateLimiter
import com.intellij.openapi.components.Service
import com.intellij.openapi.util.registry.Registry
import com.intellij.util.text.DateFormatUtil
import org.jetbrains.plugins.github.exceptions.GithubRateLimitExceededException
import org.jetbrains.plugins.github.exceptions.GithubSecondaryRateLimitExceededException
import org.jetbrains.plugins.github.i18n.GithubBundle
import java.io.InputStream
import java.net.URI
import java.net.http.HttpResponse
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

internal const val MAX_CONCURRENT_REQUESTS_REGISTRY_KEY = "github.api.max.concurrent.requests"

/**
 * The default maximum number of concurrent requests.
 * GitHub allows no more than 100 concurrent requests:
 * https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api?apiVersion=2026-03-10#about-secondary-rate-limits.
 * The default stays below that limit.
 */
internal const val DEFAULT_MAX_CONCURRENT_REQUESTS = 50

/**
 * The time that the requests of a budget fail without a call to the server
 * after a primary rate limit error that doesn't report the reset time.
 */
private val PRIMARY_RATE_LIMIT_COOLDOWN: Duration = 1.minutes

/**
 * The pause after a secondary rate limit error without the `Retry-After` header.
 * GitHub asks to wait at least one minute:
 * https://docs.github.com/en/rest/using-the-rest-api/best-practices-for-using-the-rest-api?apiVersion=2026-03-10#handle-rate-limit-errors-appropriately.
 */
private val SECONDARY_RATE_LIMIT_WAIT: Duration = 1.minutes

/**
 * Limits GitHub API requests to one server with one token.
 *
 * All executors share the limits, so they hold no matter how many executors the plugin creates.
 * The host and the port of the request URL identify the server.
 * GitHub counts the limits for each user, and for each IP address without a token,
 * so each token and the requests without a token have limits of their own.
 * Two tokens of the same user have separate limits here, then the responses of each token correct its budget.
 *
 * Three limits apply:
 * * the number of concurrent requests, which the registry key [MAX_CONCURRENT_REQUESTS_REGISTRY_KEY] sets;
 * * the primary rate limit of GitHub, separately for GraphQL and core REST requests.
 *   When a response reports that no requests remain, the next requests of the same kind fail without a call to the server until
 *   the limit resets.
 *   A rate limit error without the reset time blocks them for [PRIMARY_RATE_LIMIT_COOLDOWN].
 *   See https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api?apiVersion=2026-03-10#about-primary-rate-limits.
 * * the secondary rate limits of GitHub.
 *   After a secondary rate limit error, the next requests to the server with the same token fail without a call to the server
 *   for the time that GitHub asks for.
 *   The failed request isn't sent again.
 *   See https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api?apiVersion=2026-03-10#about-secondary-rate-limits.
 *
 * The GraphQL API reports both rate limit errors in a response with the status 200, so the errors of the response tell about them:
 * https://docs.github.com/en/graphql/overview/rate-limits-and-query-limits-for-the-graphql-api#exceeding-the-rate-limit.
 */
@Service
internal class GHApiRateLimiter {
  /**
   * The limit reads the registry for each request, so a change of the registry key needs no restart.
   */
  private val maxConcurrentRequests: Int
    get() = Registry.intValue(MAX_CONCURRENT_REQUESTS_REGISTRY_KEY, DEFAULT_MAX_CONCURRENT_REQUESTS).coerceAtLeast(1)

  private val limiter = HttpApiRateLimiter.create<Budget> { block ->
    when (block) {
      is HttpApiRateLimitBlock.Paused -> {
        val time = DateFormatUtil.formatTime((Clock.System.now() + block.timeLeft).toEpochMilliseconds())
        GithubSecondaryRateLimitExceededException(GithubBundle.message("rate.limit.secondary.exceeded.until", time), block.timeLeft)
      }
      is HttpApiRateLimitBlock.Exhausted -> {
        val resetTime = DateFormatUtil.formatTime(block.until.toEpochMilliseconds())
        GithubRateLimitExceededException(GithubBundle.message("rate.limit.exceeded.until", resetTime), block.until)
      }
    }
  }

  /**
   * Sends the [request] with the [token], or without a token if it is `null`, and then parses the response.
   *
   * [send] sends the request and returns the response before the body is read.
   * The limiter records the budget from the rate limit headers of the response, also for a response with an error.
   * Then [parse] checks the status and reads the body.
   * The limiter records the rate limit errors that [parse] throws.
   */
  @Throws(GithubRateLimitExceededException::class)
  suspend fun <T> execute(
    request: GithubApiRequest<T>,
    token: String?,
    send: suspend () -> HttpResponse<out InputStream>,
    parse: suspend (response: HttpResponse<out InputStream>, headers: GHRateLimitHeaders) -> T,
  ): T = limiter.execute(URI.create(request.url), token, request.budget(), maxConcurrentRequests) {
    val response = send()
    val headers = GHRateLimitHeaders.parse(response)
    recordBudget(request, headers)
    try {
      parse(response, headers)
    }
    catch (e: GithubRateLimitExceededException) {
      if (e is GithubSecondaryRateLimitExceededException) {
        // the request fails, and the next requests to the server with the token fail until the pause ends
        pause(e.retryAfter ?: SECONDARY_RATE_LIMIT_WAIT)
      }
      else {
        // a 403, a 429, or the errors of a GraphQL response with the status 200
        recordPrimaryRateLimitError(request, headers)
      }
      throw e
    }
  }
}

private fun GithubApiRequest<*>.budget(): Budget? = when (this) {
  is GithubApiRequest.Post.GQLQuery -> Budget.GRAPHQL
  is GithubApiRequest.Get.JsonSearchPage<*> -> null
  else -> Budget.REST
}

/**
 * The budget that the response [headers] of the [request] report.
 * Only the `core` and the `graphql` resources count, other resources (such as `search`) have budgets of their own.
 * When the headers don't name the resource, the kind of the request selects the budget.
 *
 * @return the budget, or `null` if no budget counts the request
 */
private fun budgetOf(request: GithubApiRequest<*>, headers: GHRateLimitHeaders): Budget? = when (headers.resource) {
  null -> request.budget()
  "core" -> Budget.REST
  "graphql" -> Budget.GRAPHQL
  else -> null
}

/**
 * Records the budget of the [request] as exhausted until the reset when the response [headers] report no remaining requests.
 * [budgetOf] selects the budget.
 */
private fun HttpApiRateLimitRecorder<Budget>.recordBudget(request: GithubApiRequest<*>, headers: GHRateLimitHeaders) {
  val budget = budgetOf(request, headers) ?: return
  if (headers.remaining != 0) return
  val resetAt = headers.resetAt ?: return
  exhaust(budget, resetAt)
}

/**
 * Records the primary rate limit error of the [request] when the response [headers] don't report the full budget,
 * as on some GitHub Enterprise versions.
 * Then the budget counts as exhausted until the reset that is known, or for [PRIMARY_RATE_LIMIT_COOLDOWN].
 * An error about another resource (such as `search`) doesn't block requests.
 */
private fun HttpApiRateLimitRecorder<Budget>.recordPrimaryRateLimitError(request: GithubApiRequest<*>, headers: GHRateLimitHeaders) {
  val budget = budgetOf(request, headers) ?: return
  // recordBudget has already recorded the budget
  if (headers.remaining == 0 && headers.resetAt != null) return
  exhaustAfterError(budget, headers.resetAt, PRIMARY_RATE_LIMIT_COOLDOWN)
}

private enum class Budget { GRAPHQL, REST }
