// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.util

import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object GitLabNotifications {
  /**
   * The notification group of the GitLab plugin for errors and other important notifications. It shows a sticky balloon.
   * The shared module registers it, so the frontend and the backend can use it.
   */
  const val GROUP_ID: String = "GitLab Notifications"

  /**
   * The notification group of the GitLab plugin for minor information. It shows a balloon that closes by itself.
   * The shared module registers it, so the frontend and the backend can use it.
   */
  const val MINOR_GROUP_ID: String = "GitLab Minor Notifications"
}
