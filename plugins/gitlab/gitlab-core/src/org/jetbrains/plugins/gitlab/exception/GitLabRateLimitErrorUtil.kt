// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.exception

import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsNotifier
import com.intellij.util.text.DateFormatUtil
import org.jetbrains.annotations.Nls
import org.jetbrains.plugins.gitlab.api.GitLabRateLimitExceededException
import org.jetbrains.plugins.gitlab.notification.GitLabNotificationIds
import org.jetbrains.plugins.gitlab.util.GitLabBundle

internal object GitLabRateLimitErrorUtil {
  fun getPresentableMessage(error: GitLabRateLimitExceededException): @Nls String {
    val retryAt = error.retryAt ?: return GitLabBundle.message("rate.limit.exceeded")
    return GitLabBundle.message("rate.limit.exceeded.until", DateFormatUtil.formatTime(retryAt.toEpochMilliseconds()))
  }

  /**
   * Tells why the mention completion has no suggestions from the server.
   */
  fun notifyCompletionFailed(project: Project, error: GitLabRateLimitExceededException) {
    VcsNotifier.getInstance(project).notifyWarning(GitLabNotificationIds.GL_NOTIFICATION_COMPLETION_RATE_LIMIT,
                                                   GitLabBundle.message("rate.limit.completion.notification.title"),
                                                   getPresentableMessage(error))
  }
}
