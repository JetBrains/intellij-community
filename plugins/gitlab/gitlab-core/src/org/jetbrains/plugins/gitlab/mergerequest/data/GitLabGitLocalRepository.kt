// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.collaboration.ui.codereview.commits.CodeReviewCommit
import com.intellij.collaboration.ui.codereview.commits.toCodeReviewCommit
import com.intellij.collaboration.util.ComputedResult
import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.collaboration.util.map
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.util.DiffUserDataKeysEx
import com.intellij.dvcs.repo.Repository
import com.intellij.openapi.diff.impl.patch.TextFilePatch
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.actions.VcsContextFactory
import com.intellij.openapi.vcs.changes.actions.diff.ChangeDiffRequestProducer
import com.intellij.openapi.vcs.history.ShortVcsRevisionNumber
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.vcs.git.repo.GitOperationState
import com.intellij.vcs.log.Hash
import com.intellij.vcsUtil.VcsUtil
import git4idea.GitBranch
import git4idea.GitLocalBranch
import git4idea.GitPushUtil
import git4idea.GitRemoteBranch
import git4idea.GitRevisionNumber
import git4idea.GitStandardLocalBranch
import git4idea.GitStandardRemoteBranch
import git4idea.changes.GitTextFilePatchWithHistory
import git4idea.changes.createVcsChange
import git4idea.changes.getDiffComputer
import git4idea.config.GitSharedSettings
import git4idea.history.GitLogUtil
import git4idea.push.GitPushTarget
import git4idea.push.GitPushTargetType
import git4idea.remote.GitRemoteUrlCoordinates
import git4idea.remote.hosting.GitCodeReviewUtils
import git4idea.remote.hosting.GitRemoteBranchesUtil
import git4idea.remote.hosting.HostedGitRepositoryRemote
import git4idea.remote.hosting.changesSignalFlow
import git4idea.remote.hosting.findFirstRemoteBranchTrackedByCurrent
import git4idea.remote.hosting.gitRemotesFlow
import git4idea.remote.hosting.infoFlow
import git4idea.remote.hosting.isInCurrentHistory
import git4idea.remote.hosting.localCommitsSyncStatus
import git4idea.remote.hosting.ui.ResolveConflictsLocallyCoordinates
import git4idea.remote.hosting.ui.ResolveConflictsLocallyViewModelUtil
import git4idea.remote.hosting.ui.ResolveConflictsMethod
import git4idea.repo.GitRemote
import git4idea.validators.GitRefNameValidator
import git4idea.workingTrees.GitWorkingTreesService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.mergerequest.util.GitLabMergeRequestBranchUtil

/**
 * The git repository of [remote].
 *
 * The changes use [GitRevisionNumber], so that the code which loads their content can use them.
 */
internal class GitLabGitLocalRepository(private val remote: GitRemoteUrlCoordinates) : GitLabLocalRepository {
  private val repository = remote.repository

  override val root: FilePath = VcsUtil.getFilePath(repository.root)

  override val changes: Flow<Unit> = repository.changesSignalFlow()

  override fun filePath(relativePath: String): FilePath = VcsUtil.getFilePath(repository.root, relativePath)

  override fun revisionNumber(sha: String): ShortVcsRevisionNumber = GitRevisionNumber(sha)

  override fun isInSync(details: GitLabMergeRequestFullDetails): Boolean? {
    val remoteMrBranchHash = details.getSourceRemoteDescriptor(remote)?.let {
      GitRemoteBranchesUtil.findRemote(repository, it)
    }?.let {
      val branch = GitStandardRemoteBranch(it, details.sourceBranch)
      repository.branches.getHash(branch)
    } ?: return null
    val knownHead = details.diffRefs?.headSha ?: return null
    return remoteMrBranchHash.asString() == knownHead
  }

  override suspend fun ensureRevisionsFetched(details: GitLabMergeRequestFullDetails, revisions: List<String>) {
    if (GitCodeReviewUtils.testRevisionsExist(repository, revisions)) return

    GitCodeReviewUtils.fetch(repository, remote.remote, details.targetBranch)
    GitCodeReviewUtils.fetch(repository, remote.remote, """merge-requests/${details.iid}/head:""")

    check(GitCodeReviewUtils.testRevisionsExist(repository, revisions)) {
      "Failed to fetch some revisions"
    }
  }

  override suspend fun loadPatches(baseRev: String, headRev: String, paths: List<String>): List<TextFilePatch> =
    GitCodeReviewUtils.loadPatches(repository, baseRev, headRev, paths)

  override fun hasIncomingCommits(commits: List<String>): Flow<ComputedResult<Boolean>?> =
    flowOf(commits).localCommitsSyncStatus(repository).map { result -> result?.map { it?.incoming == true } }

  override suspend fun fetchAndCheckoutBranch(details: GitLabMergeRequestFullDetails) {
    GitLabMergeRequestBranchUtil.fetchAndCheckoutBranch(remote, details)
  }

  override fun isCheckedOut(details: GitLabMergeRequestFullDetails): Flow<Boolean> = repository.infoFlow().map {
    val sourceRemote = details.getSourceRemoteDescriptor(remote)
    if (sourceRemote != null) {
      GitRemoteBranchesUtil.testRemoteBranchCheckedOut(repository, sourceRemote, details.sourceBranch)
    }
    else {
      val specialRef = details.getSpecialRemoteBranchForHead(remote.remote)
      GitRemoteBranchesUtil.testRemoteBranchCheckedOut(repository, specialRef)
    }
  }

  override val canCreateWorktree: Flow<Boolean> = gitRemotesFlow(repository.project).map { isWorktreeCreationSupported() }

  override fun isWorktreeCreationSupported(): Boolean = GitWorkingTreesService.isWorktreeCreationSupported(repository)

  override suspend fun fetchAndCheckoutBranchInNewWorktree(
    details: GitLabMergeRequestFullDetails,
    projectCoordinates: GitLabProjectCoordinates,
    account: GitLabAccount,
  ) {
    GitLabMergeRequestBranchUtil.fetchAndCheckoutBranchInNewWorktree(remote, details, projectCoordinates to account)
  }

  override suspend fun fetchAndShowBranchInLog(details: GitLabMergeRequestFullDetails) {
    GitLabMergeRequestBranchUtil.fetchAndShowRemoteBranchInLog(remote, details)
  }

  override val operationState: Flow<GitOperationState> = repository.infoFlow().map { it.state.toOperationState() }.distinctUntilChanged()

  override fun isCurrentBranchTracking(remote: HostedGitRepositoryRemote, branchName: String): Flow<Boolean> =
    repository.infoFlow().map { info ->
      val upstream = info.findFirstRemoteBranchTrackedByCurrent() ?: return@map false
      upstream.nameForRemoteOperations == branchName && upstream.remote == GitRemoteBranchesUtil.findRemote(repository, remote)
    }.distinctUntilChanged()

  override val currentBranchUpstream: Flow<GitRemoteBranch?> = repository.infoFlow().map { info ->
    val upstream = info.findFirstRemoteBranchTrackedByCurrent()
    UpstreamTip(upstream, upstream?.let { info.remoteBranchesWithHashes[it] })
  }.distinctUntilChanged().map { it.upstream }

  override val currentBranch: GitStandardLocalBranch?
    get() = repository.currentBranch

  override fun findTrackedBranch(localBranchName: String): GitRemoteBranch? =
    repository.getBranchTrackInfo(localBranchName)?.remoteBranch

  override suspend fun findBranchHashes(headBranch: GitBranch, baseBranch: GitBranch): GitLabLocalRepository.BranchHashes {
    val info = repository.info
    fun findHash(branch: GitBranch): Hash? =
      if (branch.isRemote) info.remoteBranchesWithHashes[branch] else info.localBranchesWithHashes[branch]
    return GitLabLocalRepository.BranchHashes(findHash(headBranch), findHash(baseBranch))
  }

  override suspend fun loadCommits(baseRevision: Hash, headRevision: Hash): List<CodeReviewCommit> =
    withContext(Dispatchers.IO) {
      GitLogUtil.collectMetadata(repository.project, repository.root, "$baseRevision..$headRevision").commits
        .map { it.toCodeReviewCommit() }
    }

  override fun findPushTarget(remote: GitRemote, branch: GitStandardLocalBranch): GitLabLocalRepository.PushTarget? {
    val localBranch = branch.toGitLocalBranch()
    val pushTarget = GitPushUtil.findPushTarget(repository, remote, localBranch) ?: return null
    val branches = repository.branches
    val isInSync = branches.getHash(localBranch) == branches.getHash(pushTarget.branch)
    return GitLabLocalRepository.PushTarget(pushTarget.branch, isInSync)
  }

  override suspend fun pushBranch(remote: GitRemote, branch: GitStandardLocalBranch, remoteBranch: GitRemoteBranch) {
    val localBranch = branch.toGitLocalBranch()
    val pushTarget = GitPushUtil.findPushTarget(repository, remote, localBranch)
    check(pushTarget != null && pushTarget.branch == remoteBranch) {
      "The push target of the branch ${branch.name} on the remote ${remote.name} is not ${remoteBranch.name} now"
    }
    GitPushUtil.pushBranch(repository, localBranch, pushTarget)
  }

  override suspend fun pushToNewBranch(remote: GitRemote, branch: GitStandardLocalBranch, remoteBranchName: String): GitRemoteBranch {
    val cleanBranchName = GitRefNameValidator.getInstance().cleanUpBranchName(remoteBranchName)
    val pushTarget = GitPushTarget(GitStandardRemoteBranch(remote, cleanBranchName), true, GitPushTargetType.TRACKING_BRANCH)
    GitPushUtil.pushBranch(repository, branch.toGitLocalBranch(), pushTarget)
    return pushTarget.branch
  }

  private fun GitStandardLocalBranch.toGitLocalBranch(): GitLocalBranch = this as? GitLocalBranch ?: GitLocalBranch(fullName)

  override fun isBranchProtected(branchName: String): Boolean =
    GitSharedSettings.getInstance(repository.project).isBranchProtected(branchName)

  override fun isInCurrentHistory(sha: String): Flow<Boolean?> = repository.isInCurrentHistory(flowOf(sha))

  override suspend fun resolveConflicts(request: ResolveConflictsLocallyCoordinates, method: ResolveConflictsMethod) {
    ResolveConflictsLocallyViewModelUtil.resolveConflicts(repository.project, repository, request, method)
  }

  override suspend fun findFilePath(file: VirtualFile): FilePath? {
    if (!file.isValid || file.isDirectory || !VfsUtilCore.isAncestor(repository.root, file, true)) return null
    return VcsContextFactory.getInstance().createFilePathOn(file)
  }

  override suspend fun loadContentAfter(change: RefComparisonChange): String = withContext(Dispatchers.IO) {
    val content = coroutineToIndicator {
      change.createVcsChange(repository.project).afterRevision?.content ?: ""
    }
    StringUtil.convertLineSeparators(content)
  }

  override suspend fun loadDiffRequest(change: RefComparisonChange, patch: GitTextFilePatchWithHistory?): DiffRequest {
    val changeDiffProducer = ChangeDiffRequestProducer.create(repository.project, change.createVcsChange(repository.project))
                             ?: error("Could not create diff producer from $change")
    return coroutineToIndicator {
      changeDiffProducer.process(UserDataHolderBase(), ProgressManager.getInstance().progressIndicator ?: EmptyProgressIndicator())
    }.apply {
      if (patch != null) {
        putUserData(DiffUserDataKeysEx.CUSTOM_DIFF_COMPUTER, patch.getDiffComputer())
      }
    }
  }

  override suspend fun isLinkedWorktree(): Boolean =
    GitWorkingTreesService.getInstance(repository.project).isCurrentProjectLinkedWorktree()

  override suspend fun deleteWorktree() {
    GitWorkingTreesService.getInstance(repository.project).deleteCurrentProjectWorktree()
  }

  /**
   * The equality of [GitRemoteBranch] ignores the commit, so the [hash] makes a moved tip a new value.
   */
  private data class UpstreamTip(val upstream: GitRemoteBranch?, val hash: Hash?)

  private fun Repository.State.toOperationState(): GitOperationState = when (this) {
    Repository.State.NORMAL -> GitOperationState.NORMAL
    Repository.State.MERGING -> GitOperationState.MERGE
    Repository.State.REBASING -> GitOperationState.REBASE
    Repository.State.GRAFTING -> GitOperationState.CHERRY_PICK
    Repository.State.REVERTING -> GitOperationState.REVERT
    Repository.State.DETACHED -> GitOperationState.DETACHED_HEAD
  }
}
