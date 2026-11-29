// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details.model

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.modelState
import com.intellij.collaboration.ui.codereview.details.data.ReviewRequestState
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewBranchesViewModel
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewDetailsViewModel
import com.intellij.collaboration.ui.codereview.issues.processIssueIdsHtml
import com.intellij.collaboration.ui.icon.IconsProvider
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import git4idea.remote.hosting.GitRemoteUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabProject
import org.jetbrains.plugins.gitlab.mergerequest.data.reviewState
import org.jetbrains.plugins.gitlab.mergerequest.ui.details.GitLabMergeRequestViewModel
import org.jetbrains.plugins.gitlab.ui.GitLabMarkdownToHtmlConverter

@ApiStatus.Internal
interface GitLabMergeRequestDetailsViewModel : CodeReviewDetailsViewModel, GitLabMergeRequestViewModel {
  val isLoading: StateFlow<Boolean>

  val detailsReviewFlowVm: GitLabMergeRequestReviewFlowViewModel
  val branchesVm: CodeReviewBranchesViewModel
  val statusVm: GitLabMergeRequestStatusViewModel
  val changesVm: GitLabMergeRequestChangesViewModel

  val showTimelineRequests: Flow<Unit>

  fun showTimeline()

  override fun refreshData()
}

private val LOG = logger<GitLabMergeRequestDetailsViewModel>()

internal class GitLabMergeRequestDetailsViewModelImpl(
  project: Project,
  parentCs: CoroutineScope,
  currentUser: GitLabUserDTO,
  projectData: GitLabProject,
  gitRemote: GitRemoteUrl,
  private val mergeRequest: GitLabMergeRequest,
  avatarIconsProvider: IconsProvider<GitLabUserDTO>,
  htmlConverter: GitLabMarkdownToHtmlConverter,
  preferredProjectAndAccount: Pair<GitLabProjectCoordinates, GitLabAccount>,
) : GitLabMergeRequestDetailsViewModel {

  private val cs = parentCs.childScope(this::class)

  override val number: String = "!${mergeRequest.iid}"
  override val url: String = mergeRequest.url
  override val author: GitLabUserDTO = mergeRequest.author

  override val title: StateFlow<String> = mergeRequest.details.map { it.title }.map { title ->
    htmlConverter.convertToHtml(title)
  }.modelState(cs, LOG, "")
  override val description: StateFlow<String> = mergeRequest.details.map { it.description }.map { description ->
    processIssueIdsHtml(project, description)
  }.modelState(cs, LOG, "")
  override val descriptionHtml: StateFlow<String?> = mergeRequest.details.map { it.description }.map {
    if (it.isNotBlank()) htmlConverter.convertToHtml(it) else it
  }.modelState(cs, LOG, null)
  override val reviewRequestState: StateFlow<ReviewRequestState> = mergeRequest.details.mapState { it.reviewState }

  override val isLoading: StateFlow<Boolean> = mergeRequest.isLoading

  private val _showTimelineRequests = MutableSharedFlow<Unit>()
  override val showTimelineRequests: Flow<Unit> = _showTimelineRequests.asSharedFlow()

  override fun showTimeline() {
    cs.launch {
      _showTimelineRequests.emit(Unit)
    }
  }

  override val detailsReviewFlowVm = GitLabMergeRequestReviewFlowViewModel.create(
    project, cs, currentUser, projectData, mergeRequest, avatarIconsProvider
  )
  override val branchesVm = GitLabMergeRequestBranchesViewModel(
    project,
    cs,
    mergeRequest,
    projectData.localRepository,
    preferredProjectAndAccount
  )
  override val statusVm = GitLabMergeRequestStatusViewModelImpl(
    cs,
    gitRemote,
    projectData.projectCoordinates.serverPath,
    mergeRequest,
    projectData.localRepository
  )
  override val changesVm = GitLabMergeRequestChangesViewModelImpl(project, cs, mergeRequest, projectData.localRepository, htmlConverter)

  override fun reloadData() {
    cs.launchNow {
      mergeRequest.reloadData()
    }
  }

  override fun refreshData() {
    cs.launch {
      mergeRequest.refreshData()
    }
  }
}