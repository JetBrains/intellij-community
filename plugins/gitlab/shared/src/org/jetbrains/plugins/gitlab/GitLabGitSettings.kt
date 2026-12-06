// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab

import com.intellij.openapi.components.service
import org.jetbrains.annotations.ApiStatus

/**
 * The git settings that the GitLab settings page reads.
 *
 * The backend registers this application service over the git settings of the application.
 */
@ApiStatus.Internal
interface GitLabGitSettings {
  /**
   * The git setting "Use credential helper". When it is on, git does not use the GitLab accounts of the IDE, and the
   * settings page shows a warning.
   */
  val isUseCredentialHelper: Boolean

  companion object {
    fun getInstance(): GitLabGitSettings = service<GitLabGitSettings>()
  }
}
