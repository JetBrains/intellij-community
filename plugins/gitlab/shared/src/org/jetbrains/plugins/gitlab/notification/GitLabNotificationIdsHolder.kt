// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.notification

import com.intellij.notification.impl.NotificationIdsHolder
import org.jetbrains.annotations.ApiStatus


@ApiStatus.Internal
object GitLabNotificationIds {
  const val GL_NOTIFICATION_UPLOAD_FILE_ERROR: String = "gitlab.upload.file.action.error"
  const val GL_NOTIFICATION_LOGIN_FAILED: String = "gitlab.login.failed"
  const val GL_NOTIFICATION_COMPLETION_RATE_LIMIT: String = "gitlab.completion.rate.limit"
}

class GitLabNotificationIdsHolder : NotificationIdsHolder {
  override fun getNotificationIds(): List<String> = listOf(
    GitLabNotificationIds.GL_NOTIFICATION_UPLOAD_FILE_ERROR,
    GitLabNotificationIds.GL_NOTIFICATION_LOGIN_FAILED,
    GitLabNotificationIds.GL_NOTIFICATION_COMPLETION_RATE_LIMIT,
  )
}