// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting

import git4idea.GitRemoteBranch
import git4idea.GitStandardLocalBranch
import git4idea.repo.GitRepoInfo
import git4idea.repo.GitRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

interface HostedGitRepositoriesManager<M : HostedGitRemoteMapping> {
  val knownRepositoriesState: StateFlow<Set<M>>
}

val <M : HostedGitRemoteMapping> HostedGitRepositoriesManager<M>.knownRepositories: Set<M>
  get() = knownRepositoriesState.value

fun <M : HostedGitRemoteMapping> HostedGitRepositoriesManager<M>.findKnownRepositories(repository: GitRepository): List<M> =
  knownRepositories.filter {
    it is HostedGitRepositoryMapping && it.remote.repository == repository
  }

/**
 * Emits the hosted repository mapping and the remote branch tracked by the current local branch (the branch whose
 * pull/merge request the current branch is reviewed against), or `null` when the current branch tracks no hosted branch.
 *
 * Re-emits not only when the tracked branch changes, but also when its tip commit moves (e.g. after a push): review
 * features rely on this to re-resolve "which PR/MR corresponds to the current branch" without requiring a branch switch.
 * [GitRemoteBranch] equality ignores the commit it points to, so the tip hash is folded into the dedup key explicitly.
 */
fun <M : HostedGitRepositoryMapping> HostedGitRepositoriesManager<M>.findHostedRemoteBranchTrackedByCurrent(repository: GitRepository)
  : Flow<Pair<M, GitRemoteBranch>?> =
  findHostedRemoteBranchTrackedBy(repository) { it.findFirstRemoteBranchTrackedByCurrent() }

/**
 * Same as [findHostedRemoteBranchTrackedByCurrent], but for an arbitrary local [branch], not the current branch of
 * [repository]. Used for a branch checked out in a linked worktree, since that branch is usually not the
 * repository's current branch.
 */
fun <M : HostedGitRepositoryMapping> HostedGitRepositoriesManager<M>.findHostedRemoteBranchTrackedBy(
  repository: GitRepository,
  branch: GitStandardLocalBranch,
): Flow<Pair<M, GitRemoteBranch>?> =
  findHostedRemoteBranchTrackedBy(repository) { it.findFirstRemoteBranchTrackedBy(branch) }

private fun <M : HostedGitRepositoryMapping> HostedGitRepositoriesManager<M>.findHostedRemoteBranchTrackedBy(
  repository: GitRepository,
  findRemoteBranch: (GitRepoInfo) -> GitRemoteBranch?,
): Flow<Pair<M, GitRemoteBranch>?> =
  knownRepositoriesState.combine(
    repository.infoFlow()
      .map { info ->
        val branch = findRemoteBranch(info)
        branch to branch?.let { info.remoteBranchesWithHashes[it] }
      }
      .distinctUntilChanged()
  ) { repositories, (branch, _) ->
    if (branch == null) {
      null
    }
    else {
      repositories.find {
        it.remote.repository == repository && it.remote.remote == branch.remote
      }?.let {
        it to branch
      }
    }
  }