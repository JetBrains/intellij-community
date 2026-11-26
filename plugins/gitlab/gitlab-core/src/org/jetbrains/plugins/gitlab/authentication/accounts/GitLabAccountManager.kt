// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.authentication.accounts

import com.intellij.collaboration.auth.AccountManager
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.GitLabServerPath
import org.jetbrains.plugins.gitlab.authentication.GitLabCredentials

@ApiStatus.Internal
interface GitLabAccountManager : AccountManager<GitLabAccount, GitLabCredentials> {
  fun isAccountUnique(server: GitLabServerPath, accountName: String): Boolean

  /**
   * Acquires the credentials and attempts to refresh if needed
   *
   * @throws GitLabMissingCredentialsException if the credentials could not be acquired for any reason
   * @throws GitLabCredentialsRefreshException if the credentials are expired, and the refresh failed
   */
  @Throws(GitLabMissingCredentialsException::class, GitLabCredentialsRefreshException::class)
  suspend fun getAndRefreshCredentials(account: GitLabAccount): GitLabCredentials
}