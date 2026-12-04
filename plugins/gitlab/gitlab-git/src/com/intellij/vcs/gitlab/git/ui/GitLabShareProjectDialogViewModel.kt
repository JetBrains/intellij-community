// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.gitlab.git.ui

import com.intellij.collaboration.api.HttpStatusErrorException
import com.intellij.collaboration.async.combineState
import com.intellij.collaboration.async.combineStates
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.ui.util.ListWithSelection
import com.intellij.collaboration.ui.util.ValidationBinding
import com.intellij.collaboration.ui.util.validationBinding
import com.intellij.collaboration.util.ComputedResult
import com.intellij.collaboration.util.fold
import com.intellij.collaboration.util.getOrNull
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.util.coroutines.childScope
import git4idea.remote.hosting.gitRemotesStateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformLatest
import org.jetbrains.plugins.gitlab.GitLabServersManager
import org.jetbrains.plugins.gitlab.api.GitLabApi
import org.jetbrains.plugins.gitlab.api.GitLabApiManager
import org.jetbrains.plugins.gitlab.api.dto.WithGitLabNamespace
import org.jetbrains.plugins.gitlab.api.request.findProject
import org.jetbrains.plugins.gitlab.api.request.getMemberNamespacesForShare
import org.jetbrains.plugins.gitlab.authentication.GitLabCredentials
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath
import java.util.Collections
import java.util.regex.Pattern

internal class GitLabShareProjectDialogViewModel(
  project: Project,
  parentCs: CoroutineScope,
  initialProjectName: @NlsSafe String,
) {
  companion object {
    private val GITLAB_REPO_PATTERN = Pattern.compile("[a-zA-Z0-9_.-]+")

    private val LOG = logger<GitLabShareProjectDialogViewModel>()
  }

  private val cs = parentCs.childScope(javaClass.name, Dispatchers.Default)

  private val accountManager: GitLabAccountManager = service<GitLabAccountManager>()
  private val accounts: StateFlow<Set<GitLabAccount>> = accountManager.accountsState

  private val existingRemotes = gitRemotesStateIn(project, cs, started = SharingStarted.Eagerly)
    .mapState { remotes -> remotes.map { it.remote.name }.toSet() }

  //region: underlying properties
  private val _account: MutableStateFlow<GitLabAccount?> = MutableStateFlow(accounts.value.firstOrNull())
  private val _namespace: MutableStateFlow<@NlsSafe WithGitLabNamespace?> = MutableStateFlow<@NlsSafe WithGitLabNamespace?>(null)

  private val _repositoryName: MutableStateFlow<@NlsSafe String> = MutableStateFlow(initialProjectName)
  private val _remoteName: MutableStateFlow<@NlsSafe String> = MutableStateFlow(
    if ("origin" !in existingRemotes.value) "origin" else "gitlab"
  )

  val isPrivate: MutableStateFlow<Boolean> = MutableStateFlow(true)
  val description: MutableStateFlow<@NlsSafe String> = MutableStateFlow<@NlsSafe String>("")
  //endregion

  // re-emitted for every change in credentials
  @OptIn(ExperimentalCoroutinesApi::class)
  private val api: StateFlow<GitLabApi?> = _account.transformLatest { account ->
    if (account == null) {
      emit(null)
      return@transformLatest
    }

    coroutineScope {
      with(serviceAsync<GitLabAccountManager>()) {
        getCredentialsFlow(account)
          .map { Unit }
          .withInitial(Unit)
          .map { findCredentials(account) }
          .collect { credentials ->
            emit(
              if (credentials == null) null
              else serviceAsync<GitLabApiManager>().getClient(account.server, credentials.accessToken))
          }
      }
    }
  }.stateIn(cs, SharingStarted.Eagerly, null)

  //region: required view data
  private val namespacesCache = Collections.synchronizedMap(mutableMapOf<String, List<WithGitLabNamespace>>())
  private val namespacesReloadRequests = MutableSharedFlow<Unit>(replay = 1)

  @OptIn(ExperimentalCoroutinesApi::class)
  val namespaces: StateFlow<ComputedResult<List<WithGitLabNamespace>>> = combine(_account, api, namespacesReloadRequests.withInitial(Unit)) { account, api, _ -> account to api }
    .transformLatest { (account, api) ->
      if (account == null) return@transformLatest //don't do anything

      // cache hit
      if (namespacesCache.containsKey(account.id)) {
        emit(ComputedResult.success(namespacesCache[account.id]!!))
        return@transformLatest
      }

      // no valid token!
      if (api == null) {
        emit(ComputedResult.failure(NoTokenAvailableException(account)))
        return@transformLatest
      }

      // cache miss -> start loading
      emit(ComputedResult.loading())

      runCatching {
        val glMetadata = serviceAsync<GitLabServersManager>().getMetadata(api)
        api.graphQL.getMemberNamespacesForShare(glMetadata).toList().flatten()
      }
        .onFailure { error ->
          LOG.info("Cannot load namespaces for account $account:", error)
          emit(ComputedResult.failure(error))
        }
        .onSuccess { namespaces ->
          namespacesCache.put(account.id, namespaces)
          emit(ComputedResult.success(namespaces))
        }
    }
    .stateIn(cs, SharingStarted.Eagerly, ComputedResult.loading())

  fun reloadNamespaces() {
    cs.launchNow {
      if (namespacesCache.remove(_account.value!!.id) != null) {
        namespacesReloadRequests.emit(Unit)
      }
    }
  }

  val reloginRequired: StateFlow<Boolean> = namespaces.mapState {
    it.fold(
      onInProgress = { false },
      onSuccess = { false },
      onFailure = { (it is HttpStatusErrorException && it.statusCode == 401) || it is NoTokenAvailableException }
    )
  }

  val hasValidAccount: StateFlow<Boolean> = _account.combineState(reloginRequired) { account, reloginRequired ->
    account != null && !reloginRequired
  }
  //endregion

  //region: validation util
  @OptIn(FlowPreview::class)
  private val isExistingRepository: StateFlow<Boolean> =
    combine(_repositoryName.debounce(500), _namespace, _account, api) { name, namespace, account, api ->
      if (account == null || api == null || namespace == null) return@combine false

      LOG.info("Checking for existing repositories at coordinates: ${account.server}/${namespace.fullPath}/$name")
      api.graphQL.findProject(GitLabProjectPath(namespace.fullPath, name)) != null
    }.stateIn(cs, SharingStarted.Eagerly, false)

  private val accountValidationError: StateFlow<@NlsContexts.DialogMessage String?> =
    _account.combineState(namespaces) { account, namespaces ->
      val error = namespaces.result?.exceptionOrNull()
      (if (error != null && account != null && error is HttpStatusErrorException && error.statusCode == 401)
        GitLabBundle.message("share.validation.invalidToken", account.name)
      else null)
      ?: if (account == null) GitLabBundle.message("share.validation.noAccount") else null
    }

  private val namespaceValidationError: StateFlow<@NlsContexts.DialogMessage String?> =
    _namespace
      .combineState(namespaces) { namespace, namespaces -> namespace to namespaces }
      .combineState(_account) { (namespace, namespaces), account ->
        val error = namespaces.result?.exceptionOrNull()
        (if (error != null && account != null && (error !is HttpStatusErrorException || error.statusCode != 401)) // auth errors covered by account validation
          GitLabBundle.message("share.validation.cannotLoadNamespaces", account.name)
        else null)
        ?: (if (namespace == null) GitLabBundle.message("share.validation.noNamespace") else null)
      }

  private val repositoryNameValidationError: StateFlow<@NlsContexts.DialogMessage String?> =
    combine(_repositoryName, isExistingRepository) { repositoryName, isExistingRepository ->
      (if (repositoryName.isBlank()) GitLabBundle.message("share.validation.noRepoName") else null)
      ?: (if (!GITLAB_REPO_PATTERN.matcher(repositoryName).matches()) GitLabBundle.message("share.validation.invalidRepoName") else null)
      ?: (if (isExistingRepository) GitLabBundle.message("share.validation.repoAlreadyExists") else null)
    }.stateIn(cs, SharingStarted.Eagerly, null)

  private val remoteNameValidationError: StateFlow<@NlsContexts.DialogMessage String?> =
    combine(_remoteName, existingRemotes) { remoteName, existingRemotes ->
      (if (remoteName.isBlank()) GitLabBundle.message("share.validation.noRemoteName") else null)
      ?: (if (existingRemotes.contains(remoteName)) GitLabBundle.message("share.validation.remoteAlreadyExists") else null)
    }.stateIn(cs, SharingStarted.Eagerly, null)
  //endregion

  //region: validated bindable properties
  val accountValidation: ValidationBinding<GitLabAccount?> = _account.validationBinding(accountValidationError)
  val namespaceValidation: ValidationBinding<WithGitLabNamespace?> = _namespace.validationBinding(namespaceValidationError)

  val repositoryName: ValidationBinding<@NlsSafe String> = _repositoryName.validationBinding(repositoryNameValidationError)
  val remoteName: ValidationBinding<@NlsSafe String> = _remoteName.validationBinding(remoteNameValidationError)
  //endregion

  /**
   * The accounts and the selected account.
   * When the accounts do not have the account of [selectAccount], the first account is selected.
   */
  val accountSelection: StateFlow<ListWithSelection<GitLabAccount>> = combineStates(accounts, _account) { accounts, account ->
    ListWithSelection.simple(accounts.toList(), account)
  }

  /**
   * The loaded namespaces and the selected namespace.
   * The list is empty while the namespaces load and after they fail to load.
   */
  val namespaceSelection: StateFlow<ListWithSelection<WithGitLabNamespace>> =
    combineStates(namespaces, _namespace) { namespaces, namespace ->
      ListWithSelection.simple(namespaces.getOrNull().orEmpty(), namespace)
    }

  init {
    cs.launchNow {
      namespaces.collect { namespacesResult ->
        val namespaces = namespacesResult.getOrNull().orEmpty()
        if (_namespace.value == null || _namespace.value !in namespaces) {
          _namespace.value = namespaces.firstOrNull()
        }
      }
    }

    cs.launchNow {
      accounts.collect { accounts ->
        if (_account.value == null || _account.value !in accounts) {
          _account.value = accounts.firstOrNull()
        }
      }
    }
  }

  val state
    get() = GitLabShareProjectDialogResult(
      api.value!!,
      _namespace.value!!,
      repositoryName.value,
      remoteName.value,
      isPrivate.value,
      description.value,
    )

  /**
   * Selects [account] when the accounts have it.
   */
  fun selectAccount(account: GitLabAccount) {
    _account.value = account
  }

  /**
   * Selects [namespace] when the loaded namespaces have it.
   */
  fun selectNamespace(namespace: WithGitLabNamespace) {
    _namespace.value = namespace
  }

  fun updateAccount(account: GitLabAccount, credentials: GitLabCredentials) {
    cs.launchNow {
      accountManager.updateAccount(account, credentials)
    }
  }
}

internal data class GitLabShareProjectDialogResult(
  val api: GitLabApi,
  val namespace: WithGitLabNamespace,

  val repositoryName: @NlsSafe String,
  val remoteName: @NlsSafe String,

  val isPrivate: Boolean,
  val description: @NlsSafe String,
)

private class NoTokenAvailableException(account: GitLabAccount)
  : RuntimeException("No token for account ${account.name}")
