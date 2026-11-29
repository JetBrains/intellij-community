// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.util

import com.intellij.collaboration.async.combineState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping

@ApiStatus.Internal
object GitLabMergeRequestsUtil {
  fun repoAndAccountState(
    projectsState: StateFlow<Set<GitLabRemoteMapping>>,
    accountsState: StateFlow<Set<GitLabAccount>>,
    selectedUrlAndAccountId: Pair<String, String>?
  ): StateFlow<Pair<GitLabRemoteMapping, GitLabAccount>?> {
    val (url, accountId) = selectedUrlAndAccountId ?: return MutableStateFlow(null)
    return projectsState.combineState(accountsState) { repositories, accounts ->
      val repo = repositories.find { it.remoteUrl.url == url } ?: return@combineState null
      val account = accounts.find { it.id == accountId } ?: return@combineState null
      repo to account
    }
  }
}