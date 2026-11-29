// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting.ui

import com.intellij.collaboration.ui.Either
import com.intellij.collaboration.util.SingleCoroutineLauncher
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.coroutines.flow.mapStateIn
import git4idea.GitRemoteBranch
import git4idea.GitStandardRemoteBranch
import git4idea.branch.GitBrancher
import git4idea.fetch.GitFetchSupport
import git4idea.i18n.GitBundle
import git4idea.remote.hosting.GitRemoteBranchesUtil
import git4idea.remote.hosting.HostedGitRepositoryRemote
import git4idea.repo.GitRemote
import git4idea.repo.GitRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Experimental
object ResolveConflictsLocallyViewModelUtil {
  fun <Error : Any> createIn(
    parentCs: CoroutineScope,
    project: Project,
    gitRepository: GitRepository,
    hasConflicts: Flow<Boolean?>,
    requestOrError: Flow<Either<Error, ResolveConflictsLocallyCoordinates>>,
    initialRequestOrErrorState: Either<Error, ResolveConflictsLocallyCoordinates>
  ): ResolveConflictsLocallyViewModel<Error> =
    ResolveConflictsLocallyViewModelImpl(parentCs, project, gitRepository, hasConflicts, requestOrError, initialRequestOrErrorState)

  /**
   * Fetches the base branch of [request], checks out its head branch, and rebases the head branch onto the base branch
   * or merges the base branch into it, by [method].
   * It adds a missing remote of [request] to [gitRepository] first.
   */
  @ApiStatus.Internal
  suspend fun resolveConflicts(
    project: Project,
    gitRepository: GitRepository,
    request: ResolveConflictsLocallyCoordinates,
    method: ResolveConflictsMethod,
  ) {
    val repositories = listOf(gitRepository)
    when (method) {
      ResolveConflictsMethod.REBASE -> prepareAndPerformUpdate(project, gitRepository, request) { brancher, baseBranch ->
        brancher.rebase(repositories, baseBranch)
      }
      ResolveConflictsMethod.MERGE -> prepareAndPerformUpdate(project, gitRepository, request) { brancher, baseBranch ->
        brancher.merge(baseBranch, GitBrancher.DeleteOnMergeOption.NOTHING, repositories, false)
      }
    }
  }

  private suspend fun prepareAndPerformUpdate(
    project: Project,
    gitRepository: GitRepository,
    request: ResolveConflictsLocallyCoordinates,
    updater: suspend (brancher: GitBrancher, baseBranch: GitRemoteBranch) -> Unit,
  ) {
    val headRemote = getOrCreateRemote(gitRepository, request.headRemoteDescriptor) ?: return
    val headBranch = GitStandardRemoteBranch(headRemote, request.headRefName)

    val baseRemote = getOrCreateRemote(gitRepository, request.baseRemoteDescriptor) ?: return
    val baseBranch = GitStandardRemoteBranch(baseRemote, request.baseRefName)

    // Fetch base ref
    val fetcher = GitFetchSupport.fetchSupport(project)
    withContext(Dispatchers.IO) {
      withBackgroundProgress(project, GitBundle.message("git.fetch.progress")) {
        fetcher.fetch(gitRepository, baseRemote, baseBranch.nameForRemoteOperations)
      }
    }

    // Checkout the head branch
    withContext(Dispatchers.EDT) {
      GitRemoteBranchesUtil.checkoutRemoteBranch(gitRepository, headBranch)
    }

    // Rebase or merge on the base ref
    val brancher = GitBrancher.getInstance(project)

    return updater(brancher, baseBranch)
  }

  private suspend fun getOrCreateRemote(gitRepository: GitRepository, remoteDescriptor: HostedGitRepositoryRemote): GitRemote? =
    GitRemoteBranchesUtil.findOrCreateRemote(gitRepository, remoteDescriptor)
}

private class ResolveConflictsLocallyViewModelImpl<Error : Any>(
  parentCs: CoroutineScope,
  private val project: Project,
  private val gitRepository: GitRepository,
  hasConflicts: Flow<Boolean?>,
  requestOrError: Flow<Either<Error, ResolveConflictsLocallyCoordinates>>,
  initialRequestOrErrorState: Either<Error, ResolveConflictsLocallyCoordinates>
) : ResolveConflictsLocallyViewModel<Error> {
  private val cs: CoroutineScope = parentCs.childScope("Resolve Conflicts Locally Scope")
  private val taskLauncher = SingleCoroutineLauncher(cs.childScope("Resolve Conflicts Locally Task"))

  private val requestFlow: StateFlow<ResolveConflictsLocallyCoordinates?>
    get() = requestOrError.mapStateIn(cs) { it.asRightOrNull() }

  override val isBusy: StateFlow<Boolean> = taskLauncher.busy

  override val hasConflicts: StateFlow<Boolean?> =
    hasConflicts.stateIn(cs, SharingStarted.Lazily, null)
  override val requestOrError: StateFlow<Either<Error, ResolveConflictsLocallyCoordinates>> =
    requestOrError.stateIn(cs, SharingStarted.Lazily, initialRequestOrErrorState)

  override fun performResolveConflicts(chooseMethod: suspend () -> ResolveConflictsMethod?) {
    taskLauncher.launch {
      val method = chooseMethod() ?: return@launch
      val request = requestFlow.value ?: return@launch
      ResolveConflictsLocallyViewModelUtil.resolveConflicts(project, gitRepository, request, method)
    }
  }
}