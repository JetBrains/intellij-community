// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui

import com.intellij.collaboration.async.combineState
import com.intellij.collaboration.async.mapScoped
import com.intellij.collaboration.async.mapState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.gitlab.GitLabProjectsAndAccountsUtil
import org.jetbrains.plugins.gitlab.GitLabRepositoriesManager
import org.jetbrains.plugins.gitlab.api.GitLabProjectConnection
import org.jetbrains.plugins.gitlab.api.GitLabProjectConnectionManager
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabProjectDefaultAccountHolder
import org.jetbrains.plugins.gitlab.mergerequest.GitLabMergeRequestsPreferences
import org.jetbrains.plugins.gitlab.mergerequest.ui.toolwindow.model.GitLabRepositoryAndAccountSelectorViewModel
import org.jetbrains.plugins.gitlab.mergerequest.util.GitLabMergeRequestsUtil
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class GitLabProjectViewModel(
  private val project: Project,
  parentCs: CoroutineScope,
) {
  private val cs = parentCs.childScope(javaClass.name, Dispatchers.Default)

  private val connectionManager: GitLabProjectConnectionManager = project.service<GitLabProjectConnectionManager>()
  private val projectsManager: GitLabRepositoriesManager = project.service<GitLabRepositoriesManager>()
  private val accountManager: GitLabAccountManager = service<GitLabAccountManager>()
  private val vmFactory = project.service<GitLabConnectedProjectViewModelFactory>()

  val isAvailable: StateFlow<Boolean> = projectsManager.knownRepositoriesState.mapState(cs) {
    it.isNotEmpty()
  }

  val connectedProjectVm: StateFlow<GitLabConnectedProjectViewModel?> =
    connectionManager.connectionState.mapScoped { connection ->
      connection?.let { vmFactory.create(project, this, accountManager, projectsManager, it, ::activate) }
    }.stateIn(cs, SharingStarted.Eagerly, null)

  val selectorVm: StateFlow<GitLabRepositoryAndAccountSelectorViewModel?> = isAvailable.mapScoped {
    val preferences = project.service<GitLabMergeRequestsPreferences>()
    GitLabRepositoryAndAccountSelectorViewModel(
      project, this, projectsManager, accountManager, project.service<GitLabProjectDefaultAccountHolder>(),
      onSelected = { mapping, account ->
        connect(mapping, account)
      }
    ).apply {
      // Make sure the first found selected repo and account will be selected
      launch {
        val (repo, account) =
          GitLabMergeRequestsUtil.repoAndAccountState(
            projectsManager.knownRepositoriesState,
            accountManager.accountsState,
            preferences.selectedUrlAndAccountId ?: return@launch
          ).filterNotNull().first()

        selectRepoAndAccount(repo, account)
        submitSelection()
      }
    }
  }.stateIn(cs, SharingStarted.Eagerly, null)

  private val _activationRequests = MutableSharedFlow<Unit>(1)
  val activationRequests: Flow<Unit> = _activationRequests.asSharedFlow()

  private val singleProjectAndAccountState: StateFlow<Pair<GitLabRemoteMapping, GitLabAccount>?> =
    GitLabProjectsAndAccountsUtil.createSingleProjectAndAccountState(cs, projectsManager, accountManager)

  val canSwitchProject: StateFlow<Boolean> =
    combineState(cs, connectedProjectVm, singleProjectAndAccountState) { currentProjectContext, currentSingleRepoAndAccountState ->
      // project can be switched when any project is selected and there are no 1-1 mapping with project and account
      currentProjectContext != null && currentSingleRepoAndAccountState == null
    }

  fun switchProject() {
    cs.launch {
      project.service<GitLabMergeRequestsPreferences>().selectedUrlAndAccountId = null
      connectionManager.closeConnection()
    }
  }

  /**
   * Awaits the initialization and tries to log in if there's a fitting repo and account
   * Will do nothing if auto-login is disabled via registry
   */
  internal suspend fun loginIfPossible() {
    if (!Registry.`is`("vcs.gitlab.connect.silently", true)) return
    // Skip once connected
    if (connectionManager.connectionState.value != null) return
    selectorVm.first()?.submitSelection()
  }

  private suspend fun connect(mapping: GitLabRemoteMapping, account: GitLabAccount): GitLabProjectConnection? {
    val current = connectionManager.connectionState.value
    if (current != null && current.repo.repository == mapping.repository && current.account == account) return current
    val connection = connectionManager.openConnection(mapping, account)
    project.service<GitLabMergeRequestsPreferences>().selectedUrlAndAccountId = mapping.remoteUrl.url to account.id
    return connection
  }

  fun activate() {
    _activationRequests.tryEmit(Unit)
  }

  /**
   * @param preferredProjectAndAccount connects directly to this project and account.
   * The [selectorVm] heuristics need exactly one known project and account, and a new merge request worktree can have more.
   * [action] always runs against the view model for [preferredProjectAndAccount].
   * When no mapping for the project appears within [mappingTimeout], [action] does not run.
   * When the connection closes or changes before its view model appears, [action] does not run.
   */
  internal fun activateAndAwaitProject(
    preferredProjectAndAccount: Pair<GitLabProjectCoordinates, GitLabAccount>? = null,
    mappingTimeout: Duration = PREFERRED_PROJECT_MAPPING_TIMEOUT,
    action: GitLabConnectedProjectViewModel.() -> Unit,
  ) {
    doActivateAndAwaitProject(preferredProjectAndAccount, mappingTimeout, action)
  }

  /**
   * Does the same as [activateAndAwaitProject] and returns the job of the activation.
   */
  @VisibleForTesting
  internal fun doActivateAndAwaitProject(
    preferredProjectAndAccount: Pair<GitLabProjectCoordinates, GitLabAccount>? = null,
    mappingTimeout: Duration = PREFERRED_PROJECT_MAPPING_TIMEOUT,
    action: GitLabConnectedProjectViewModel.() -> Unit,
  ): Job {
    return cs.launch {
      _activationRequests.emit(Unit)
      if (preferredProjectAndAccount == null) {
        connectedProjectVm.filterNotNull().first().action()
        return@launch
      }

      val (expectedProjectCoordinates, account) = preferredProjectAndAccount
      val mapping = withTimeoutOrNull(mappingTimeout) {
        projectsManager.knownRepositoriesState
          .mapNotNull { mappings -> mappings.find { it.repository == expectedProjectCoordinates } }
          .first()
      }
      if (mapping == null) {
        LOG.warn("No Git remote for GitLab project $expectedProjectCoordinates appeared in $mappingTimeout, skipping the requested action")
        return@launch
      }
      val connection = connect(mapping, account) ?: return@launch
      val (currentConnection, vm) = combine(connectionManager.connectionState, connectedProjectVm, ::Pair)
        .first { (currentConnection, vm) -> currentConnection !== connection || vm?.connectionId == connection.id }
      if (currentConnection === connection) {
        vm?.action()
      }
    }
  }

  companion object {
    private val LOG = logger<GitLabProjectViewModel>()

    private val PREFERRED_PROJECT_MAPPING_TIMEOUT: Duration = 1.minutes
  }
}
