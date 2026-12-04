// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting.ui

import com.intellij.collaboration.auth.ServerAccount
import com.intellij.collaboration.ui.util.ListWithSelection
import git4idea.remote.hosting.HostedGitRemoteMapping
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface RepositoryAndAccountSelectorViewModel<M : HostedGitRemoteMapping, A : ServerAccount> {
  val repositoriesState: StateFlow<Set<M>>

  /**
   * The sorted repositories and the selected repository.
   * When the repositories do not have the repository of [selectRepo], the first repository is selected.
   */
  val repoListSelectionState: StateFlow<ListWithSelection<M>>

  /**
   * The selected repository of [repoListSelectionState].
   */
  val repoSelectionState: StateFlow<M?>

  /**
   * The accounts of the server of the selected repository.
   */
  val accountsState: StateFlow<List<A>>

  /**
   * The accounts sorted by name and the selected account.
   * When the accounts do not have the account of [selectAccount], the default account or the first account is selected.
   */
  val accountListSelectionState: StateFlow<ListWithSelection<A>>

  /**
   * The selected account of [accountListSelectionState].
   */
  val accountSelectionState: StateFlow<A?>
  val canPersistCredentials: StateFlow<Boolean>
    get() = MutableStateFlow(true).asStateFlow()

  val errorState: StateFlow<Error?>
  val missingCredentialsState: StateFlow<Boolean?>

  val busyState: StateFlow<Boolean>

  val submitAvailableState: StateFlow<Boolean>
  fun submitSelection()

  /**
   * Selects [repo] when the repositories have it, now or later.
   */
  fun selectRepo(repo: M)

  /**
   * Selects [account] when the accounts have it, now or later.
   */
  fun selectAccount(account: A)

  fun selectRepoAndAccount(projectMapping: M, account: A)

  sealed interface Error {
    class SubmissionError(val repo: HostedGitRemoteMapping, val account: ServerAccount, val exception: Throwable) : Error
    object MissingCredentials : Error
  }
}