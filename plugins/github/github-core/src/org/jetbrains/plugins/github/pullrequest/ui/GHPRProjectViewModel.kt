// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.combineState
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapScoped
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.util.URIUtil
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.github.api.GHRepositoryCoordinates
import org.jetbrains.plugins.github.authentication.accounts.GHAccountManager
import org.jetbrains.plugins.github.authentication.accounts.GithubAccount
import org.jetbrains.plugins.github.pullrequest.GHRepositoryConnectionManager
import org.jetbrains.plugins.github.pullrequest.config.GithubPullRequestsProjectUISettings
import org.jetbrains.plugins.github.pullrequest.ui.selector.GHRepositoryAndAccountSelectorViewModel
import org.jetbrains.plugins.github.util.GHGitRepositoryMapping
import org.jetbrains.plugins.github.util.GHHostedRepositoriesManager

@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class GHPRProjectViewModel(private val project: Project, parentCs: CoroutineScope) {
  private val accountManager: GHAccountManager get() = service()
  private val repositoriesManager: GHHostedRepositoriesManager get() = project.service()
  private val connectionManager: GHRepositoryConnectionManager get() = project.service()
  private val settings: GithubPullRequestsProjectUISettings
    get() = GithubPullRequestsProjectUISettings.getInstance(project)

  private val cs = parentCs.childScope(this::class)

  val isAvailable: StateFlow<Boolean> = repositoriesManager.knownRepositoriesState.mapState(cs) {
    it.isNotEmpty()
  }

  private val _activationRequests = MutableSharedFlow<Unit>(1)
  @ApiStatus.Internal
  val activationRequests: Flow<Unit> = _activationRequests.asSharedFlow()

  private val singleRepoAndAccountState: StateFlow<Pair<GHGitRepositoryMapping, GithubAccount>?> =
    combineState(cs, repositoriesManager.knownRepositoriesState, accountManager.accountsState) { repos, accounts ->
      repos.singleOrNull()?.let { repo ->
        accounts.singleOrNull { URIUtil.equalWithoutSchema(it.server.toURI(), repo.repository.serverPath.toURI()) }?.let {
          repo to it
        }
      }
    }

  val selectorVm: GHRepositoryAndAccountSelectorViewModel by lazy {
    val vm = GHRepositoryAndAccountSelectorViewModel(cs, repositoriesManager, accountManager, ::connect)
    cs.launchNow {
      combine(repositoriesManager.knownRepositoriesState, connectionManager.connectionState, ::Pair).collectLatest { (repos, connection) ->
        if (connection != null) {
          return@collectLatest
        }
        val (url, account) = settings.selectedUrlAndAccount ?: return@collectLatest
        val repo = repos.find {
          it.remote.url == url
        } ?: return@collectLatest
        with(vm) {
          repoSelectionState.value = repo
          accountSelectionState.value = account
          submitSelection()
        }
      }
    }

    //TODO: only do when UI is showing
    cs.launchNow {
      combine(singleRepoAndAccountState, connectionManager.connectionState, ::Pair).collect { (repoAndAccount, connection) ->
        // Skip once connected, else a later re-emission would reconnect and cancel in-flight work.
        if (repoAndAccount != null && connection == null) {
          with(vm) {
            repoSelectionState.value = repoAndAccount.first
            accountSelectionState.value = repoAndAccount.second
            submitSelection()
          }
        }
      }
    }
    vm
  }

  private suspend fun connect(repo: GHGitRepositoryMapping, account: GithubAccount) {
    withContext(cs.coroutineContext) {
      // Compare by repository coordinates, not mapping equality: the same repo can re-resolve to a
      // structurally different mapping (e.g. after git sync), which would otherwise trigger a needless
      // reconnect that cancels in-flight work (e.g. a diff load).
      val current = connectionManager.connectionState.value
      if (current != null && current.repo.repository == repo.repository && current.account == account) {
        return@withContext
      }
      connectionManager.openConnection(repo, account)
      settings.selectedUrlAndAccount = repo.remote.url to account
    }
  }

  private val vmFactory = project.service<GHPRConnectedProjectViewModelFactory>()

  val connectedProjectVm: StateFlow<GHPRConnectedProjectViewModel?> by lazy {
    project.service<GHRepositoryConnectionManager>().connectionState
      .mapScoped { ctx -> ctx?.let { vmFactory.create(project, this, it, ::activate) } }
      .stateIn(cs, SharingStarted.Lazily, null)
  }

  fun canResetRemoteOrAccount(): Boolean = connectionManager.connectionState.value != null && singleRepoAndAccountState.value == null

  fun resetRemoteAndAccount() {
    cs.launch {
      settings.selectedUrlAndAccount = null
      connectionManager.closeConnection()
    }
  }

  fun activate() {
    _activationRequests.tryEmit(Unit)
  }

  /**
   * @param preferredRepoAndAccount connects directly to this repository/account instead of relying on
   * [selectorVm]'s auto-connect heuristics, which need exactly one known repo/account - not true for a
   * freshly opened PR worktree. [action] always runs against the vm for [preferredRepoAndAccount], never
   * a stale one left by a racing heuristic connection.
   */
  fun activateAndAwaitProject(
    preferredRepoAndAccount: Pair<GHRepositoryCoordinates, GithubAccount>? = null,
    action: GHPRConnectedProjectViewModel.() -> Unit,
  ) {
    cs.launch {
      _activationRequests.emit(Unit)
      val connectedRepository = preferredRepoAndAccount?.let { (repositoryCoordinates, account) ->
        val mapping = repositoriesManager.knownRepositoriesState
          .first { repos -> repos.any { it.repository == repositoryCoordinates } }
          .find { it.repository == repositoryCoordinates }
        if (mapping != null) {
          connect(mapping, account)
          repositoryCoordinates
        }
        else null
      }
      connectedProjectVm.filterNotNull().first { connectedRepository == null || it.repository == connectedRepository }.action()
    }
  }

  fun loginIfPossible() {
    // init selector, so that auto-login is done automatically
    selectorVm
  }
}
