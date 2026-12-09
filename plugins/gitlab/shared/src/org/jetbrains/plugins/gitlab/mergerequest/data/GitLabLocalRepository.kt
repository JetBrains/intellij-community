// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.collaboration.ui.codereview.commits.CodeReviewCommit
import com.intellij.collaboration.util.ComputedResult
import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.diff.requests.DiffRequest
import com.intellij.openapi.diff.impl.patch.TextFilePatch
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.history.ShortVcsRevisionNumber
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.vcs.git.repo.GitOperationState
import com.intellij.vcs.log.Hash
import git4idea.GitBranch
import git4idea.GitRemoteBranch
import git4idea.GitStandardLocalBranch
import git4idea.remote.hosting.HostedGitRepositoryRemote
import git4idea.remote.hosting.ui.ResolveConflictsLocallyCoordinates
import git4idea.remote.hosting.ui.ResolveConflictsMethod
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount

/**
 * The local git repository of a GitLab project, as the merge request data and the review in editors need it.
 */
@ApiStatus.Internal
interface GitLabLocalRepository {
  /**
   * The root of the git repository.
   */
  val root: FilePath

  /**
   * Builds the path of a changed file from a path relative to the repository root.
   */
  fun filePath(relativePath: String): FilePath

  /**
   * Builds the revision of a change from a commit SHA.
   */
  fun revisionNumber(sha: String): ShortVcsRevisionNumber

  /**
   * Whether the local branch of the merge request has the head that the server knows, re-emitted when the repository changes.
   * The flow emits `null` when this is unknown.
   * It reads the source project, the source branch and the head SHA of [details].
   * It reads the branches of the repository and their hashes. It runs no git command.
   */
  fun isInSync(details: GitLabMergeRequestFullDetails): Flow<Boolean?>

  /**
   * Fetches the [revisions] of the merge request, when the repository does not have them.
   */
  suspend fun ensureRevisionsFetched(details: GitLabMergeRequestFullDetails, revisions: List<String>)

  /**
   * Reads the patches between [baseRev] and [headRev] from the repository.
   *
   * @param paths limits the patches to these paths, relative to the repository root
   * @throws com.intellij.openapi.vcs.VcsException when git fails
   * @throws com.intellij.openapi.diff.impl.patch.PatchSyntaxException when the output of git is not a patch
   */
  suspend fun loadPatches(baseRev: String, headRev: String, paths: List<String>): List<TextFilePatch>

  /**
   * Whether the local branch misses some of the [commits] of the merge request, re-emitted when the repository changes.
   * The flow emits `null` while this is unknown.
   */
  fun hasIncomingCommits(commits: List<String>): Flow<ComputedResult<Boolean>?>

  /**
   * Fetches the source branch of the merge request and checks it out.
   */
  suspend fun fetchAndCheckoutBranch(details: GitLabMergeRequestFullDetails)

  /**
   * Whether the current branch tracks the source branch of the merge request, re-emitted when the repository changes.
   * It reads the IID, the source project and the source branch of [details], and the branches of the repository.
   * For a merge request with no source project, it compares the head with the special ref of the merge request.
   * This check runs a git command.
   */
  fun isCheckedOut(details: GitLabMergeRequestFullDetails): Flow<Boolean>

  /**
   * Whether the user can check out a branch of this repository in a new git worktree.
   * The result depends on all the repositories of the project, so the flow emits again when they change.
   * It reads the repositories of the project and the worktree feature flag. It runs no git command.
   */
  val canCreateWorktree: Flow<Boolean>

  /**
   * Whether the user can check out a branch of this repository in a new git worktree, at the time of the call.
   * It reads the repositories of the project, their worktrees and the worktree feature flag. It runs no git command.
   */
  fun isWorktreeCreationSupported(): Boolean

  /**
   * Fetches the source branch of the merge request, checks it out in a new git worktree, and opens the worktree as a
   * new project. The new project then connects to [projectCoordinates] with [account] and shows the merge request.
   */
  suspend fun fetchAndCheckoutBranchInNewWorktree(
    details: GitLabMergeRequestFullDetails,
    projectCoordinates: GitLabProjectCoordinates,
    account: GitLabAccount,
  )

  /**
   * Fetches the source and the target branches of the merge request, and shows the source branch in the VCS log.
   */
  suspend fun fetchAndShowBranchInLog(details: GitLabMergeRequestFullDetails)

  /**
   * The operation in progress in the repository, for example a merge or a rebase, re-emitted when it changes.
   * The flow emits the current state at once when the collection starts. It runs no git command.
   */
  val operationState: Flow<GitOperationState>

  /**
   * Whether the current branch tracks the branch [branchName] of [remote], re-emitted when the repository changes.
   * Only the upstream of the current branch counts, not another local branch that tracks the same branch.
   * It reads the branches of the repository, and its remotes only when the name of the upstream matches.
   * It runs no git command.
   */
  fun isCurrentBranchTracking(remote: HostedGitRepositoryRemote, branchName: String): Flow<Boolean>

  /**
   * The upstream of the current branch, or `null` when the current branch tracks no remote branch.
   * The flow emits the current upstream at once.
   * It emits again when the upstream changes or when its tip moves, for example after a push.
   * It reads the branches of the repository and their hashes. It runs no git command.
   */
  val currentBranchUpstream: Flow<GitRemoteBranch?>

  /**
   * The current branch, or `null` when the head is detached.
   * It reads the branches of the repository. It runs no git command.
   */
  val currentBranch: GitStandardLocalBranch?

  /**
   * The remote branch that the local branch [localBranchName] tracks, or `null` when it tracks no remote branch.
   * It reads the branches of the repository. It runs no git command.
   */
  fun findTrackedBranch(localBranchName: String): GitRemoteBranch?

  /**
   * The commits at the tips of [headBranch] and [baseBranch], read from one state of the repository.
   * The flow emits the current hashes at once, and emits again when they change.
   * It reads the branches of the repository and their hashes. It runs no git command.
   */
  fun branchHashes(headBranch: GitBranch, baseBranch: GitBranch): Flow<BranchHashes>

  /**
   * Loads the commits that [headRevision] has and [baseRevision] does not have. This runs `git log`.
   *
   * @throws com.intellij.openapi.vcs.VcsException when git fails
   */
  suspend fun loadCommits(baseRevision: Hash, headRevision: Hash): List<CodeReviewCommit>

  /**
   * The remote branch on the git remote of the GitLab project that the local [branch] pushes to.
   * The flow emits the current push target at once, and emits again when the push target or its sync state changes.
   * It emits `null` when [branch] has no remote branch on the git remote of the GitLab project.
   * A change of the push refspec alone shows only at the next repository change, because git sends no event for it.
   * It reads the repository state. It runs no git command.
   */
  fun pushTarget(branch: GitStandardLocalBranch): Flow<PushTarget?>

  /**
   * Pushes the local [branch] to [remoteBranch], which is the push target of [branch] that [pushTarget] gives.
   * The cancellation of the coroutine stops `git push`.
   *
   * @throws IllegalStateException when the push target of [branch] is not [remoteBranch] now, or git fails to push
   */
  suspend fun pushBranch(branch: GitStandardLocalBranch, remoteBranch: GitRemoteBranch)

  /**
   * Pushes the local [branch] to a new branch on the git remote of the GitLab project,
   * sets the new branch as the upstream of [branch], and returns the new branch.
   * The function first changes [remoteBranchName], which the user enters, to a valid git branch name.
   * The cancellation of the coroutine stops `git push`.
   *
   * @throws IllegalStateException when git fails to push
   */
  suspend fun pushToNewBranch(branch: GitStandardLocalBranch, remoteBranchName: String): GitRemoteBranch

  /**
   * Whether the git settings of the project protect the branch [branchName] from a force push.
   * It reads the settings. It runs no git command.
   */
  suspend fun isBranchProtected(branchName: String): Boolean

  /**
   * Whether the commit [sha] is an ancestor of the head, re-emitted when the head changes.
   * The flow emits `null` while this is unknown. The check runs a git command.
   */
  fun isInCurrentHistory(sha: String): Flow<Boolean?>

  /**
   * Fetches the base branch of [request], checks out its head branch, and rebases or merges it by [method].
   * It adds a missing remote of [request] first.
   */
  suspend fun resolveConflicts(request: ResolveConflictsLocallyCoordinates, method: ResolveConflictsMethod)

  /**
   * The path of [file] in the repository, or `null` when [file] is not a file of the repository.
   */
  suspend fun findFilePath(file: VirtualFile): FilePath?

  /**
   * The content of the file after [change], with the line separators converted to `\n`.
   */
  suspend fun loadContentAfter(change: RefComparisonChange): String

  /**
   * Loads the diff request of [change] with the file contents before and after the change.
   * It reads the contents with git.
   */
  suspend fun loadDiffRequest(change: RefComparisonChange): DiffRequest

  /**
   * Whether the project is a linked git worktree. The user can delete this worktree after a review submit.
   */
  suspend fun isLinkedWorktree(): Boolean

  /**
   * Starts to delete the linked git worktree of the project. The deletion continues after the project closes.
   */
  suspend fun deleteWorktree()

  /**
   * The commits at the tips of a head branch and a base branch.
   * A hash is `null` when the repository does not know the branch.
   */
  data class BranchHashes(val headHash: Hash?, val baseHash: Hash?)

  /**
   * The remote branch that a local branch pushes to.
   *
   * @property isInSync true when [remoteBranch] has the same commit as the local branch
   */
  data class PushTarget(val remoteBranch: GitRemoteBranch, val isInSync: Boolean)
}
