// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details.model

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.ui.Either
import com.intellij.collaboration.util.SingleCoroutineLauncher
import com.intellij.vcs.git.repo.GitOperationState
import git4idea.remote.hosting.GitRemoteUrl
import git4idea.remote.hosting.HostedGitRepositoryRemote
import git4idea.remote.hosting.ui.ResolveConflictsLocallyCoordinates
import git4idea.remote.hosting.ui.ResolveConflictsLocallyViewModel
import git4idea.remote.hosting.ui.ResolveConflictsMethod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepository
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepositoryUtil
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeStatus
import org.jetbrains.plugins.gitlab.mergerequest.data.getResolveConflictsCoordinates
import org.jetbrains.plugins.gitlab.mergerequest.ui.details.model.GitLabResolveConflictsLocallyError.AlreadyResolvedLocally
import org.jetbrains.plugins.gitlab.mergerequest.ui.details.model.GitLabResolveConflictsLocallyError.DetailsNotLoaded
import org.jetbrains.plugins.gitlab.mergerequest.ui.details.model.GitLabResolveConflictsLocallyError.MergeInProgress
import org.jetbrains.plugins.gitlab.mergerequest.ui.details.model.GitLabResolveConflictsLocallyError.SourceRepositoryNotFound

typealias GitLabResolveConflictsLocallyViewModel = ResolveConflictsLocallyViewModel<GitLabResolveConflictsLocallyError>

private val REPO_MERGING_STATES = setOf(GitOperationState.REBASE, GitOperationState.MERGE)

fun GitLabResolveConflictsLocallyViewModel(
  parentCs: CoroutineScope,
  gitRemote: GitRemoteUrl,
  mergeRequest: GitLabMergeRequest,
  localRepository: GitLabLocalRepository,
): GitLabResolveConflictsLocallyViewModel =
  GitLabResolveConflictsLocallyViewModelImpl(parentCs, gitRemote, mergeRequest, localRepository)

private class GitLabResolveConflictsLocallyViewModelImpl(
  parentCs: CoroutineScope,
  gitRemote: GitRemoteUrl,
  private val mergeRequest: GitLabMergeRequest,
  private val localRepository: GitLabLocalRepository,
) : GitLabResolveConflictsLocallyViewModel {
  private val cs: CoroutineScope = parentCs.childScope(this::class)
  private val taskLauncher = SingleCoroutineLauncher(cs)

  override val isBusy: StateFlow<Boolean> = taskLauncher.busy

  override val hasConflicts: StateFlow<Boolean?> = mergeRequest.details.map {
    when (it.mergeStatus) {
      GitLabMergeStatus.CHECKING, GitLabMergeStatus.CANNOT_BE_MERGED_RECHECK, GitLabMergeStatus.UNCHECKED -> null
      GitLabMergeStatus.CAN_BE_MERGED -> false
      GitLabMergeStatus.CANNOT_BE_MERGED -> true
    }
  }.stateIn(cs, SharingStarted.Lazily, null)

  @OptIn(ExperimentalCoroutinesApi::class)
  override val requestOrError: StateFlow<Either<GitLabResolveConflictsLocallyError, ResolveConflictsLocallyCoordinates>> =
    combine(
      mergeRequest.details.map { details ->
        val request = details.getResolveConflictsCoordinates(gitRemote)
        val baseSha = details.diffRefs?.baseSha
        if (request == null || baseSha == null) null
        else ResolvedLocallyCheck(baseSha, request.headRemoteDescriptor, request.headRefName)
      }.distinctUntilChanged().flatMapLatest { check ->
        if (check == null) flowOf(false) else isResolvedLocally(check)
      }.withInitial(false),
      mergeRequest.details,
      GitLabLocalRepositoryUtil.observe(localRepository) { getOperationState() }
    ) { isResolvedLocally, details, operationState ->
      if (operationState in REPO_MERGING_STATES) return@combine Either.left(MergeInProgress)

      val request = details.getResolveConflictsCoordinates(gitRemote) ?: return@combine Either.left(SourceRepositoryNotFound)

      if (isResolvedLocally) return@combine Either.left(AlreadyResolvedLocally)

      Either.right(request)
    }.stateIn(cs, SharingStarted.Lazily, Either.left(DetailsNotLoaded))

  /**
   * The base commit is in the current history, and the current branch tracks the head branch.
   * The upstream is read only while the base commit is in the history.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private fun isResolvedLocally(check: ResolvedLocallyCheck): Flow<Boolean> =
    localRepository.isInCurrentHistory(check.baseSha).map { it ?: false }.distinctUntilChanged().flatMapLatest { isBaseInHistory ->
      if (!isBaseInHistory) flowOf(false)
      else GitLabLocalRepositoryUtil.observe(localRepository) { isCurrentBranchTracking(check.headRemote, check.headBranch) }
    }

  override fun performResolveConflicts(chooseMethod: suspend () -> ResolveConflictsMethod?) {
    taskLauncher.launch {
      val method = chooseMethod() ?: return@launch
      val request = requestOrError.value.asRightOrNull() ?: return@launch
      localRepository.resolveConflicts(request, method)
    }
  }
}

private data class ResolvedLocallyCheck(val baseSha: String, val headRemote: HostedGitRepositoryRemote, val headBranch: String)

sealed interface GitLabResolveConflictsLocallyError {
  data object AlreadyResolvedLocally : GitLabResolveConflictsLocallyError
  data object MergeInProgress : GitLabResolveConflictsLocallyError
  data object SourceRepositoryNotFound : GitLabResolveConflictsLocallyError
  data object DetailsNotLoaded : GitLabResolveConflictsLocallyError
}
