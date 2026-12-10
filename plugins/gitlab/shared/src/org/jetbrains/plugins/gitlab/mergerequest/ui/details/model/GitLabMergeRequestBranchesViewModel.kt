// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details.model

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewBranches
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewBranchesViewModel
import com.intellij.collaboration.util.SingleCoroutineLauncher
import com.intellij.openapi.project.Project
import com.intellij.platform.vcs.VcsUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepository
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepositoryUtil
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestFullDetails
import org.jetbrains.plugins.gitlab.util.GitLabStatistics

internal class GitLabMergeRequestBranchesViewModel(
  private val project: Project,
  parentCs: CoroutineScope,
  private val mergeRequest: GitLabMergeRequest,
  private val localRepository: GitLabLocalRepository,
  private val preferredProjectAndAccount: Pair<GitLabProjectCoordinates, GitLabAccount>,
) : CodeReviewBranchesViewModel {

  private val cs: CoroutineScope = parentCs.childScope(this::class)
  private val checkoutLauncher = SingleCoroutineLauncher(cs)

  override val isCheckoutInProgress: StateFlow<Boolean> = checkoutLauncher.busy

  override val sourceBranch: StateFlow<String> = mergeRequest.details.mapState(cs, ::getSourceBranchName)
  override val targetBranch: StateFlow<String> = mergeRequest.details.mapState(cs) { it.targetBranch }
  override val hasRemoteBranch: StateFlow<Boolean> = mergeRequest.details.mapState(cs) { it.sourceProject != null }

  private fun getSourceBranchName(details: GitLabMergeRequestFullDetails): String {
    val sourceProject = details.sourceProject
    if (sourceProject == null) {
      val diffRefs = details.diffRefs
      if (diffRefs != null) return VcsUtil.getShortHash(diffRefs.headSha)
      else return details.sourceBranch
    }
    if (details.targetProject == sourceProject) return details.sourceBranch
    val sourceProjectOwner = sourceProject.path.owner
    return "$sourceProjectOwner:${details.sourceBranch}"
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override val isCheckedOut: StateFlow<Boolean> = mergeRequest.details
    .distinctUntilChangedBy(CheckoutCheckFields::of)
    .flatMapLatest { details -> GitLabLocalRepositoryUtil.observe(localRepository) { isCheckedOut(details) } }
    .stateIn(cs, SharingStarted.Eagerly, false)

  private val _showBranchesRequests = MutableSharedFlow<CodeReviewBranches>()
  override val showBranchesRequests: SharedFlow<CodeReviewBranches> = _showBranchesRequests

  override fun fetchAndCheckoutRemoteBranch() {
    GitLabStatistics.logMrActionExecuted(project, GitLabStatistics.MergeRequestAction.BRANCH_CHECKOUT)
    checkoutLauncher.launch {
      val details = mergeRequest.details.first()
      localRepository.fetchAndCheckoutBranch(details)
    }
  }

  // A new worktree can't be created for a branch that is already checked out in the current one.
  override val canCheckoutInNewWorktree: StateFlow<Boolean> =
    combine(localRepository.canCreateWorktree, isCheckedOut) { canCreateWorktree, checkedOut ->
      canCreateWorktree && !checkedOut
    }.stateIn(cs, SharingStarted.Eagerly, false)

  override fun checkoutInNewWorktree() {
    if (!canCheckoutInNewWorktree.value) return
    GitLabStatistics.logMrActionExecuted(project, GitLabStatistics.MergeRequestAction.BRANCH_CHECKOUT)
    checkoutLauncher.launch {
      val details = mergeRequest.details.first()
      localRepository.fetchAndCheckoutBranchInNewWorktree(details, preferredProjectAndAccount.first, preferredProjectAndAccount.second)
    }
  }

  override val canShowInLog: Boolean = true
  override fun fetchAndShowInLog() {
    GitLabStatistics.logMrActionExecuted(project, GitLabStatistics.MergeRequestAction.SHOW_BRANCH_IN_LOG)
    cs.launch {
      val details = mergeRequest.details.first()
      localRepository.fetchAndShowBranchInLog(details)
    }
  }

  override fun showBranches() {
    cs.launch {
      val details = mergeRequest.details.first()
      _showBranchesRequests.emit(CodeReviewBranches(
        getSourceBranchName(details),
        details.targetBranch,
        details.sourceProject != null
      ))
    }
  }

  /**
   * The fields of the details that [GitLabLocalRepository.isCheckedOut] reads.
   * A reload of the details with the same fields does not start the check again.
   * With no source project, the check compares the head with the special ref of the merge request.
   * A fetch can move that ref with no repository event, so then each change of the details starts the check again.
   */
  private data class CheckoutCheckFields(
    val iid: String,
    val sourceProject: GitLabMergeRequestFullDetails.ProjectDetails?,
    val sourceBranch: String,
    val specialRefDetails: GitLabMergeRequestFullDetails?,
  ) {
    companion object {
      fun of(details: GitLabMergeRequestFullDetails): CheckoutCheckFields =
        CheckoutCheckFields(details.iid, details.sourceProject, details.sourceBranch, details.takeIf { it.sourceProject == null })
    }
  }
}
