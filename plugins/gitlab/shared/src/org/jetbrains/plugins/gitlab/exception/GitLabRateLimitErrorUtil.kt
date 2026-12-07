// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.exception

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.util.text.DateFormatUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.plugins.gitlab.api.GitLabRateLimitExceededException
import org.jetbrains.plugins.gitlab.notification.GitLabNotificationIds
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import org.jetbrains.plugins.gitlab.util.GitLabNotifications

@ApiStatus.Internal
object GitLabRateLimitErrorUtil {
  fun getPresentableMessage(error: GitLabRateLimitExceededException): @Nls String {
    val retryAt = error.retryAt ?: return GitLabBundle.message("rate.limit.exceeded")
    return GitLabBundle.message("rate.limit.exceeded.until", DateFormatUtil.formatTime(retryAt.toEpochMilliseconds()))
  }

  /**
   * Tells why the mention completion has no suggestions from the server.
   */
  fun notifyCompletionFailed(project: Project, error: GitLabRateLimitExceededException) {
    NotificationGroupManager.getInstance().getNotificationGroup(GitLabNotifications.GROUP_ID)
      .createNotification(GitLabBundle.message("rate.limit.completion.notification.title"), getPresentableMessage(error),
                          NotificationType.WARNING)
      .setDisplayId(GitLabNotificationIds.GL_NOTIFICATION_COMPLETION_RATE_LIMIT)
      .notify(project)
  }
}
