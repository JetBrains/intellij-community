// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.snippets

import com.intellij.collaboration.async.combineStates
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.snippets.PathHandlingMode
import com.intellij.collaboration.ui.util.ListWithSelection
import com.intellij.collaboration.ui.util.selectedItem
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.GitLabRepositoriesManager
import org.jetbrains.plugins.gitlab.api.GitLabApiManager
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates
import org.jetbrains.plugins.gitlab.api.getClient
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabProjectDefaultAccountHolder
import java.util.Optional
import kotlin.jvm.optionals.getOrNull

private val LOG = logger<GitLabCreateSnippetViewModel>()

/**
 * Representation of file contents for a single file in a snippet.
 * This could be a (multi-)selection in a file, or it could be the whole file contents.
 * Either way, the file contents should always come from the file also passed to this class.
 */
class GitLabSnippetFileContents(
  val file: VirtualFile?,
  val capturedContents: String
)

/**
 * View model for creating GitLab snippets.
 */
@ApiStatus.Experimental
@OptIn(ExperimentalCoroutinesApi::class)
internal class GitLabCreateSnippetViewModel(
  cs: CoroutineScope,
  val project: Project,
  glAccountManager: GitLabAccountManager,
  glApiManager: GitLabApiManager,
  val availablePathModes: Set<PathHandlingMode>,
  contents: Deferred<List<GitLabSnippetFileContents>>,
  _data: GitLabCreateSnippetViewModelData,
) {
  private val glAccounts: StateFlow<Set<GitLabAccount>> = glAccountManager.accountsState

  /**
   * The account of [selectAccount].
   * At first, it is the default account, or an account of the server of the project, or the first account.
   */
  private val wantedAccount: MutableStateFlow<GitLabAccount?> = run {
    val server = project.service<GitLabRepositoriesManager>().knownRepositoriesState.value.firstOrNull()?.repository?.serverPath
    val account = project.service<GitLabProjectDefaultAccountHolder>().account
                  ?: glAccounts.value.find { it.server == server }
                  ?: glAccounts.value.firstOrNull()
    MutableStateFlow(account)
  }

  /**
   * The accounts sorted by name, and the selected account.
   * When the accounts do not have the account of [selectAccount], the first account is selected.
   */
  val glAccountSelection: StateFlow<ListWithSelection<GitLabAccount>> = combineStates(glAccounts, wantedAccount) { accounts, account ->
    ListWithSelection.simple(accounts.sortedBy { it.name }, account)
  }

  /** The projects of the selected account that allow snippets. */
  private val glRepositories: StateFlow<List<GitLabProjectCoordinates>> =
    glAccountSelection.mapState { it.selectedItem }.flatMapLatest { account ->
      if (account == null) return@flatMapLatest flowOf(emptyList())

      glApiManager.getClient(account).graphQL
        .getSnippetAllowedProjects()
        .catch {
          LOG.warn("Failed to load the list of snippet-enabled projects for account $account", it)
          emit(emptyList())
        }
    }.stateIn(cs, SharingStarted.Lazily, listOf())

  /**
   * The project of [selectProject]. `Optional.empty` means that the snippet has no project.
   */
  private val wantedProject: MutableStateFlow<Optional<GitLabProjectCoordinates>> = MutableStateFlow(Optional.empty())

  /**
   * The unassigned project and [glRepositories] sorted by path, and the selected project.
   * When the list does not have the project of [selectProject], the unassigned project is selected.
   */
  val projectSelection: StateFlow<ListWithSelection<Optional<GitLabProjectCoordinates>>> =
    combineStates(glRepositories, wantedProject) { repositories, project ->
      val sortedRepositories = repositories.sortedBy { it.projectPath.toString() }.map { Optional.of(it) }
      ListWithSelection.simple(listOf(Optional.empty<GitLabProjectCoordinates>()) + sortedRepositories, project)
    }

  /**
   * Lists the collected contents for the snippet that are completely empty.
   */
  val emptyContents: Deferred<List<GitLabSnippetFileContents>> =
    cs.async { contents.await().filter { it.capturedContents.isEmpty() } }

  /**
   * Collects contents to check whether any of the contents are usable for a snippet.
   */
  val nonEmptyContents: Deferred<List<GitLabSnippetFileContents>> =
    cs.async { contents.await().filter { it.capturedContents.isNotEmpty() } }

  /**
   * Mutable flow of the current static view model data.
   */
  val data: MutableStateFlow<GitLabCreateSnippetViewModelData> = MutableStateFlow(_data)

  init {
    cs.launch {
      val projectsManager = project.serviceAsync<GitLabRepositoriesManager>()
      glRepositories.collectLatest { glProjects ->
        wantedProject.update {
          if (it.isPresent) {
            return@update it
          }

          val knownRepositories = projectsManager.knownRepositoriesState.value
          val currentRepository = knownRepositories.find { glProjects.contains(it.repository) }
                                  ?: return@update Optional.empty()
          Optional.of(currentRepository.repository)
        }
      }
    }
  }

  /**
   * Selects [account] when the accounts have it, now or later.
   */
  fun selectAccount(account: GitLabAccount) {
    wantedAccount.value = account
  }

  /**
   * Selects [project] for the snippet. `Optional.empty` selects no project.
   */
  fun selectProject(project: Optional<GitLabProjectCoordinates>) {
    wantedProject.value = project
  }

  /**
   * Converts the values in this view model to a final immutable result.
   */
  suspend fun toResult(): GitLabCreateSnippetResult? {
    val account = glAccountSelection.value.selectedItem ?: return null
    return GitLabCreateSnippetResult(
      account,
      projectSelection.value.selectedItem?.getOrNull(),
      nonEmptyContents.await(),
      data.value
    )
  }
}

/**
 * The final, immutable result of a create-snippet action dialog.
 */
internal data class GitLabCreateSnippetResult(
  val account: GitLabAccount,
  val onProject: GitLabProjectCoordinates?,
  val nonEmptyContents: List<GitLabSnippetFileContents>,
  val data: GitLabCreateSnippetViewModelData
)

/**
 * Data that can be stored and changed representing the inputs from the create-snippet dialog.
 */
internal data class GitLabCreateSnippetViewModelData(
  val title: @NlsSafe String,
  val description: @NlsSafe String,

  val isPrivate: Boolean,
  val isCopyUrl: Boolean,
  val isOpenInBrowser: Boolean,

  val pathHandlingMode: PathHandlingMode
)
