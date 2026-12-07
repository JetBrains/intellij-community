// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui

import com.intellij.openapi.components.Service
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.GitLabRateLimitExceededException
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The time that one notification about a failed mention completion covers when the error doesn't tell when to try again.
 */
private val COMPLETION_NOTIFICATION_INTERVAL: Duration = 1.minutes

/**
 * Decides when the mention completion shows a notification about a rate limit error.
 *
 * The completion sends requests for each typed character, so one notification covers the errors
 * until the time when a request can succeed, or for [COMPLETION_NOTIFICATION_INTERVAL].
 * Each server and account has its own timer.
 */
@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class GitLabCompletionRateLimitWarnings {
  private val timers = ConcurrentHashMap<CompletionScope, AtomicReference<Instant?>>()

  fun shouldWarn(account: GitLabAccount, error: GitLabRateLimitExceededException): Boolean {
    val timer = timers.computeIfAbsent(CompletionScope(account.server.uri, account.id)) { AtomicReference() }
    val now = Clock.System.now()
    val until = error.retryAt?.takeIf { it > now } ?: (now + COMPLETION_NOTIFICATION_INTERVAL)
    val previous = timer.getAndUpdate { current -> if (current != null && current > now) current else until }
    return previous == null || previous <= now
  }

  private data class CompletionScope(val server: String, val accountId: String)
}
