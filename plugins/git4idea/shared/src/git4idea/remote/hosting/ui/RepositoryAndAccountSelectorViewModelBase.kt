// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting.ui

import com.intellij.collaboration.async.combineState
import com.intellij.collaboration.async.combineStates
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.auth.AccountManager
import com.intellij.collaboration.auth.DefaultAccountHolder
import com.intellij.collaboration.auth.ServerAccount
import com.intellij.collaboration.ui.util.ListWithSelection
import com.intellij.collaboration.ui.util.selectedItem
import com.intellij.collaboration.util.URIUtil
import com.intellij.openapi.application.EDT
import com.intellij.platform.util.coroutines.childScope
import git4idea.remote.hosting.HostedGitRepositoriesManager
import git4idea.remote.hosting.HostedGitRemoteMapping
import git4idea.remote.hosting.ui.RepositoryAndAccountSelectorViewModel.Error
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

abstract class RepositoryAndAccountSelectorViewModelBase<M : HostedGitRemoteMapping, A : ServerAccount>(
  parentCs: CoroutineScope,
  repositoriesManager: HostedGitRepositoriesManager<M>,
  accountManager: AccountManager<A, *>,
  defaultAccountHolder: DefaultAccountHolder<A>?,
  private val onSelected: suspend (M, A) -> Unit
) : RepositoryAndAccountSelectorViewModel<M, A> {

  private val cs = parentCs.childScope(Dispatchers.EDT)

  final override val repositoriesState: StateFlow<Set<M>> = repositoriesManager.knownRepositoriesState

  private val wantedRepoState = MutableStateFlow<M?>(null)

  final override val repoListSelectionState: StateFlow<ListWithSelection<M>> =
    combineStates(repositoriesState, wantedRepoState) { repos, repo ->
      ListWithSelection.simple(repos.sortedBy { URIUtil.toStringWithoutScheme(it.repository.getWebURI()) }, repo)
    }

  final override val repoSelectionState: StateFlow<M?> = repoListSelectionState.mapState { it.selectedItem }

  final override val accountsState: StateFlow<List<A>> = combineStates(accountManager.accountsState, repoSelectionState) { accounts, repo ->
    if (repo == null) {
      emptyList()
    }
    else {
      accounts.filter { URIUtil.equalWithoutSchema(it.server.toURI(), repo.repository.serverPath.toURI()) }
    }
  }

  private val defaultAccount: A? = defaultAccountHolder?.account

  private val wantedAccountState = MutableStateFlow<A?>(null)

  final override val accountListSelectionState: StateFlow<ListWithSelection<A>> =
    combineStates(accountsState, wantedAccountState) { accounts, account ->
      val selected = account?.takeIf { it in accounts } ?: defaultAccount
      ListWithSelection.simple(accounts.sortedBy { it.name }, selected)
    }

  final override val accountSelectionState: StateFlow<A?> = accountListSelectionState.mapState { it.selectedItem }

  override val canPersistCredentials: StateFlow<Boolean> = accountManager.canPersistCredentials
    .stateIn(cs, SharingStarted.Eagerly, true)

  @OptIn(ExperimentalCoroutinesApi::class)
  final override val missingCredentialsState: StateFlow<Boolean?> =
    accountSelectionState.transformLatest {
      if (it == null) {
        emit(false)
      }
      else {
        emit(null)
        coroutineScope {
          val account = it
          accountManager.getCredentialsFlow(account)
            .map { Unit }
            .withInitial(Unit)
            .map { accountManager.findCredentials(account) }
            .collect { creds -> emit(creds == null) }
        }
      }
    }.stateIn(cs, SharingStarted.Eagerly, null)

  private val submissionErrorState = MutableStateFlow<Error.SubmissionError?>(null)
  final override val errorState: StateFlow<Error?> =
    combineState(cs, missingCredentialsState, submissionErrorState) { missingCredentials, submissionError ->
      if (missingCredentials == true) {
        Error.MissingCredentials
      }
      else {
        submissionError
      }
    }

  private val submittingState = MutableStateFlow(false)

  final override val busyState: StateFlow<Boolean> =
    combineState(cs, missingCredentialsState, submittingState) { missingCredentials, submitting ->
      missingCredentials == null || submitting
    }

  final override val submitAvailableState: StateFlow<Boolean> =
    combine(repoSelectionState, accountSelectionState, missingCredentialsState) { repo, acc, credsMissing ->
      repo != null && acc != null && credsMissing == false
    }.stateIn(cs, SharingStarted.Eagerly, false)

  override fun submitSelection() {
    val repo = repoSelectionState.value ?: return
    val account = accountSelectionState.value ?: return
    cs.launch {
      submittingState.value = true
      try {
        onSelected(repo, account)
        submissionErrorState.value = null
      }
      catch (ce: CancellationException) {
        throw ce
      }
      catch (e: Throwable) {
        submissionErrorState.value = Error.SubmissionError(repo, account, e)
      }
      finally {
        submittingState.value = false
      }
    }
  }

  override fun selectRepo(repo: M) {
    wantedRepoState.value = repo
  }

  override fun selectAccount(account: A) {
    wantedAccountState.value = account
  }

  override fun selectRepoAndAccount(projectMapping: M, account: A) {
    selectRepo(projectMapping)
    selectAccount(account)
  }
}