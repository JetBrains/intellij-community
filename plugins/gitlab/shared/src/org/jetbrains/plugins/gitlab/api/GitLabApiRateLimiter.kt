// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.api

import com.intellij.collaboration.api.HttpApiHelper
import com.intellij.collaboration.api.httpclient.HttpClientUtil
import com.intellij.collaboration.api.logName
import com.intellij.collaboration.api.ratelimit.HttpApiRateLimitBlock
import com.intellij.collaboration.api.ratelimit.HttpApiRateLimiter
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.util.io.HttpSecurityUtil
import com.intellij.util.text.DateFormatUtil
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import java.io.Closeable
import java.net.URLDecoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Limits GitLab API requests to one server with one token.
 *
 * All API clients share the limits, so they hold no matter how many clients the plugin creates.
 * GitLab counts the limits for each user, and for each IP address without a token.
 *
 * The general API, web, files API, packages API and deprecated API throttles of GitLab each have a budget.
 * A response that names one of these throttles in `RateLimit-Name` can block the next requests of its budget.
 * A response from another or unknown limit fails only its own request.
 * This includes GitLab.com plan limits, whose names alone do not identify their scope.
 * See https://docs.gitlab.com/administration/settings/user_and_ip_rate_limits/#multiple-rate-limiting-systems.
 *
 * The failed request isn't sent again.
 * GitLab asks to wait for the time of the `Retry-After` header:
 * https://docs.gitlab.com/user/gitlab_com/rate_limits/#when-you-exceed-a-limit.
 */
@Service
internal class GitLabApiRateLimiter {
  private val limiter = HttpApiRateLimiter.create<Budget> { block ->
    when (block) {
      // GitLab never pauses, so this branch never runs; the `when` over the sealed type needs it
      is HttpApiRateLimitBlock.Paused -> {
        val retryAt = Clock.System.now() + block.timeLeft
        GitLabRateLimitExceededException(GitLabBundle.message("rate.limit.paused.until", formatTime(retryAt)), retryAt)
      }
      is HttpApiRateLimitBlock.Exhausted ->
        GitLabRateLimitExceededException(GitLabBundle.message("rate.limit.exceeded.until", formatTime(block.until)), block.until)
    }
  }

  /**
   * Sends the [request] with [send] and records the rate limits of the response.
   *
   * @throws GitLabRateLimitExceededException when the request fails without a call to the server, or when GitLab rejects it
   */
  @Throws(GitLabRateLimitExceededException::class)
  suspend fun <T> execute(server: GitLabServerPath, request: HttpRequest, send: suspend () -> HttpResponse<out T>): HttpResponse<out T> {
    // the Authorization header holds the token, so its hash identifies the token
    val token = request.headers().firstValue(HttpSecurityUtil.AUTHORIZATION_HEADER_NAME).getOrNull()
    val budget = request.budget(server)
    return limiter.execute(request.uri(), token, budget, maxConcurrentRequests = null) {
      val response = send()
      val headers = GitLabRateLimitHeaders.parse(response)

      if (headers.remaining == 0 && headers.resetAt != null) {
        val throttleBudget = headers.name?.let(::budgetOf)
        if (throttleBudget != null) {
          exhaust(throttleBudget, headers.resetAt)
        }
      }

      if (response.statusCode() == HttpClientUtil.HTTP_TOO_MANY_REQUESTS) {
        (response.body() as? Closeable)?.close()

        val retryAt = headers.retryAfter?.let { Clock.System.now() + it }
        throw if (retryAt != null) {
          GitLabRateLimitExceededException(
            GitLabBundle.message("rate.limit.exceeded.until", formatTime(retryAt)), retryAt
          )
        }
        else {
          GitLabRateLimitExceededException(
            GitLabBundle.message("rate.limit.exceeded"), null
          )
        }
      }

      response
    }
  }
}

/**
 * Gets the budget of the throttle that the `RateLimit-Name` header [name] identifies, or `null` for another limit.
 *
 * The authenticated and the unauthenticated variants of a throttle share a budget.
 * The limiter keeps the requests of each token apart, so one budget can hold either variant.
 * The protected paths, Git and GitLab.com plan limits have no budget, because their names don't tell which requests they count.
 * See https://gitlab.com/gitlab-org/gitlab/-/blob/v18.6.0-ee/lib/gitlab/rack_attack.rb.
 */
private fun budgetOf(name: String): Budget? = when (name) {
  "throttle_authenticated_api", "throttle_unauthenticated_api" -> Budget.API
  "throttle_authenticated_web", "throttle_unauthenticated_web" -> Budget.WEB
  "throttle_authenticated_files_api", "throttle_unauthenticated_files_api" -> Budget.FILES
  "throttle_authenticated_packages_api", "throttle_unauthenticated_packages_api" -> Budget.PACKAGES
  "throttle_authenticated_deprecated_api", "throttle_unauthenticated_deprecated_api" -> Budget.DEPRECATED
  else -> null
}

private val FILES_API_PATH = Regex("""^/api/v\d+/projects/[^/]+/repository/files/.+""")
private val PACKAGES_API_PATH = Regex("""^/api/v\d+/(projects/[^/]+/|groups?/[^/]+/-/)?packages/[A-Za-z]+""")
private val GROUP_API_PATH = Regex("""^/api/v\d+/groups/[^/]+/?$""")
private val API_PATH = Regex("""^/api/|/oauth/""")
private val TRUE_VALUE = Regex("true|t|yes|y|1|on", RegexOption.IGNORE_CASE)

/**
 * Gets the budget of the throttle that counts a request to [server], or `null` for a request to another server.
 *
 * The rules follow `Gitlab::RackAttack::Request`:
 * https://gitlab.com/gitlab-org/gitlab/-/blob/v18.6.0-ee/lib/gitlab/rack_attack/request.rb.
 * When the throttle of the files, packages or deprecated API is off, the server counts its requests against the general API throttle.
 * The client can't know this before the response, so these requests check only the budget of their own throttle.
 */
private fun HttpRequest.budget(server: GitLabServerPath): Budget? {
  val relative = server.toURI().relativize(uri())
  if (relative.isAbsolute) return null
  val path = "/" + relative.rawPath
  return when {
    FILES_API_PATH.containsMatchIn(path) -> Budget.FILES
    PACKAGES_API_PATH.containsMatchIn(path) -> Budget.PACKAGES
    GROUP_API_PATH.containsMatchIn(path) && withProjects() -> Budget.DEPRECATED
    API_PATH.containsMatchIn(path) -> Budget.API
    else -> Budget.WEB
  }
}

/**
 * Whether a groups request asks for the projects of the group.
 * GitLab takes a missing or blank `with_projects` as `true`.
 */
private fun HttpRequest.withProjects(): Boolean {
  val value = uri().rawQuery?.split('&')
    ?.lastOrNull { it.substringBefore('=') == "with_projects" }
    ?.substringAfter('=', "")
    ?.let { URLDecoder.decode(it, Charsets.UTF_8) }
  return value.isNullOrBlank() || TRUE_VALUE.matches(value)
}

private enum class Budget { API, WEB, FILES, PACKAGES, DEPRECATED }

/**
 * Sends the requests of the [delegate] through the [GitLabApiRateLimiter].
 */
internal class GitLabRateLimitedHttpApiHelper(
  private val delegate: HttpApiHelper,
  private val server: GitLabServerPath,
) : HttpApiHelper by delegate {
  override suspend fun <T> sendAndAwait(request: HttpRequest, bodyHandler: HttpResponse.BodyHandler<T>): HttpResponse<out T> =
    sendAndAwait(request, request.logName(), bodyHandler)

  override suspend fun <T> sendAndAwait(
    request: HttpRequest,
    requestName: String,
    bodyHandler: HttpResponse.BodyHandler<T>,
  ): HttpResponse<out T> =
    service<GitLabApiRateLimiter>().execute(server, request) { delegate.sendAndAwait(request, requestName, bodyHandler) }
}

private fun formatTime(time: Instant): String = DateFormatUtil.formatTime(time.toEpochMilliseconds())
