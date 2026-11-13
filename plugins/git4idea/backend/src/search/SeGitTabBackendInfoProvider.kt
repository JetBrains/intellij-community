// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.search

import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.platform.searchEverywhere.SeTabBackendInfoProvider
import com.intellij.vcs.git.SeGitProviderIdUtils
import com.intellij.vcs.log.impl.VcsProjectLog
import git4idea.GitVcs

/**
 * Tells the frontend whether Search Everywhere shows the Git tab.
 *
 * The answer needs the Git VCS state and the VCS log of the project. Only the backend holds them.
 */
internal class SeGitTabBackendInfoProvider : SeTabBackendInfoProvider {
  override val tabId: String get() = SeGitProviderIdUtils.GIT_OBJECTS_ID

  override suspend fun isTabAvailable(project: Project): Boolean =
    AdvancedSettings.getBoolean("git.search.everywhere.tab.enabled")
    && ProjectLevelVcsManager.getInstance(project).checkVcsIsActive(GitVcs.NAME)
    && VcsProjectLog.getInstance(project).logManager != null
}
