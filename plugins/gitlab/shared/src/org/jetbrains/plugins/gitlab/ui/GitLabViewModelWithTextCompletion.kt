// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.ui.icon.IconsProvider
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.GitLabRateLimitExceededException
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabProject

interface GitLabViewModelWithTextCompletion {

  /**
   * Whether the mention completion shows a notification about the rate limit [error].
   * The default shows a notification for each error.
   */
  @ApiStatus.Internal
  fun shouldWarnAboutRateLimit(error: GitLabRateLimitExceededException): Boolean = true

  fun withMentionCompletionModel(consumer: (GitLabTextCompletionViewModel) -> Unit)

  companion object {
    val MENTIONS_COMPLETION_KEY: Key<GitLabViewModelWithTextCompletion> = Key.create("GitLab.Chat.MentionsContextViewModel")

    @ApiStatus.Internal
    fun create(
      project: Project,
      parentCs: CoroutineScope,
      projectData: GitLabProject,
      mergeRequest: GitLabMergeRequest,
      avatarIconsProvider: IconsProvider<GitLabUserDTO>,
      account: GitLabAccount,
    ): GitLabViewModelWithTextCompletion =
      GitLabViewModelWithTextCompletionImpl(project, parentCs, projectData, mergeRequest, avatarIconsProvider, account)
  }
}

internal class GitLabViewModelWithTextCompletionImpl(
  private val project: Project,
  parentCs: CoroutineScope,
  private val projectData: GitLabProject,
  private val mergeRequest: GitLabMergeRequest,
  private val avatarIconsProvider: IconsProvider<GitLabUserDTO>,
  private val account: GitLabAccount,
) : GitLabViewModelWithTextCompletion {
  private val cs: CoroutineScope = parentCs.childScope(this::class)

  override fun shouldWarnAboutRateLimit(error: GitLabRateLimitExceededException): Boolean =
    project.service<GitLabCompletionRateLimitWarnings>().shouldWarn(account, error)

  override fun withMentionCompletionModel(consumer: (GitLabTextCompletionViewModel) -> Unit) {
    val vmCs = cs.childScope(GitLabViewModelWithTextCompletionImpl::class.java.name)
    val vm = GitLabTextCompletionViewModelImpl(vmCs, avatarIconsProvider, projectData, mergeRequest)
    try {
      consumer(vm)
    }
    finally {
      vmCs.cancel()
    }
  }
}
