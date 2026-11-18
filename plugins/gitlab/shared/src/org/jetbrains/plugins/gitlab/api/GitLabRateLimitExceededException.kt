// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.api

import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import kotlin.time.Instant

/**
 * GitLab rejected a request because of a rate limit, or the client failed the request without a call to the server
 * while a rate limit lasts.
 *
 * See https://docs.gitlab.com/administration/settings/user_and_ip_rate_limits/#response-headers.
 *
 * @property retryAt the time after which a request can succeed, or `null` if the server didn't report it
 */
@ApiStatus.Internal
class GitLabRateLimitExceededException(message: String, val retryAt: Instant?) : IOException(message)
