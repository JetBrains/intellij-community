// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.api

import java.net.http.HttpResponse
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The rate limit headers of a GitLab API response.
 * A header that is missing or can't be parsed is `null`.
 *
 * The documentation of GitLab 18.6 and later says that GitLab sends [name], [remaining] and [resetAt] for all requests.
 * The documentation of earlier versions names them only for a 429 response.
 * GitLab sends [retryAfter] only on a 429 response.
 * The headers can describe general, web, or specialized throttles.
 * The name identifies the throttle, but does not always identify which requests share its limit.
 * See https://docs.gitlab.com/administration/settings/user_and_ip_rate_limits/#response-headers.
 */
internal class GitLabRateLimitHeaders(
  val name: String?,
  val remaining: Int?,
  val resetAt: Instant?,
  val retryAfter: Duration?,
) {
  companion object {
    const val RATE_LIMIT_NAME_HEADER: String = "RateLimit-Name"
    const val RATE_LIMIT_REMAINING_HEADER: String = "RateLimit-Remaining"
    const val RATE_LIMIT_RESET_HEADER: String = "RateLimit-Reset"
    const val RETRY_AFTER_HEADER: String = "Retry-After"

    fun parse(header: (String) -> String?): GitLabRateLimitHeaders = GitLabRateLimitHeaders(
      name = header(RATE_LIMIT_NAME_HEADER),
      remaining = header(RATE_LIMIT_REMAINING_HEADER)?.toIntOrNull(),
      resetAt = header(RATE_LIMIT_RESET_HEADER)?.toLongOrNull()?.let(Instant::fromEpochSeconds),
      // GitLab sends the number of seconds, not an HTTP date
      retryAfter = header(RETRY_AFTER_HEADER)?.toLongOrNull()?.seconds,
    )

    fun parse(response: HttpResponse<*>): GitLabRateLimitHeaders = parse { response.headers().firstValue(it).getOrNull() }
  }
}
