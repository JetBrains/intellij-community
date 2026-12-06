// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab

import git4idea.config.GitVcsApplicationSettings

/**
 * Reads the git settings from [GitVcsApplicationSettings] on each call, because the user can change them at any time.
 */
internal class BackendGitLabGitSettings : GitLabGitSettings {
  override val isUseCredentialHelper: Boolean
    get() = GitVcsApplicationSettings.getInstance().isUseCredentialHelper
}
