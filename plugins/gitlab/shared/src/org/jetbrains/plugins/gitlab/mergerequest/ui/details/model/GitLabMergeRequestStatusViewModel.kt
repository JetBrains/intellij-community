// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details.model

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.ui.codereview.details.data.CodeReviewCIJob
import com.intellij.collaboration.ui.codereview.details.data.CodeReviewCIJobState
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewStatusViewModel
import com.intellij.util.io.URLUtil
import git4idea.remote.hosting.GitRemoteUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.api.GitLabServerPath
import org.jetbrains.plugins.gitlab.api.dto.GitLabCiJobDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabPipelineDTO
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabCiJobStatus
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepository
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestState
import org.jetbrains.plugins.gitlab.mergerequest.util.GitLabMergeRequestDiscussionUtil.createAnyDiscussionsUnresolvedFlow

interface GitLabMergeRequestStatusViewModel : CodeReviewStatusViewModel {
  val hasUnresolvedDiscussionsBlockingMerge: StateFlow<Boolean>
  val shouldBeRebasedBeforeMerging: StateFlow<Boolean>
  val resolveConflictsVm: GitLabResolveConflictsLocallyViewModel
}

class GitLabMergeRequestStatusViewModelImpl(
  parentCs: CoroutineScope,
  gitRemote: GitRemoteUrl,
  private val serverPath: GitLabServerPath,
  mergeRequest: GitLabMergeRequest,
  localRepository: GitLabLocalRepository,
): GitLabMergeRequestStatusViewModel {
  private val cs = parentCs.childScope(this::class)

  private val pipeline: StateFlow<GitLabPipelineDTO?> = mergeRequest.details.mapState { it.headPipeline }

  override val hasConflicts: StateFlow<Boolean?>
    get() = resolveConflictsVm.hasConflicts

  override val hasUnresolvedDiscussionsBlockingMerge: StateFlow<Boolean> =
    @OptIn(ExperimentalCoroutinesApi::class)
    mergeRequest.details.map {
      it.onlyAllowMergeIfAllDiscussionsAreResolved
    }.distinctUntilChanged().flatMapLatest { resolveRequired ->
      if (resolveRequired) {
        createAnyDiscussionsUnresolvedFlow(mergeRequest)
      }
      else {
        flowOf(false)
      }
    }.stateIn(cs, SharingStarted.Eagerly, false)

  override val shouldBeRebasedBeforeMerging: StateFlow<Boolean> = mergeRequest.details.mapState(cs) {
    it.state == GitLabMergeRequestState.OPENED && it.userPermissions.canMerge && it.ffOnlyMerge && it.shouldBeRebased
  }

  override val ciJobs: StateFlow<List<CodeReviewCIJob>> = pipeline.mapState {
    it?.jobs?.mapNotNull { job -> job.convert() } ?: emptyList()
  }

  private val _showJobsDetailsRequests = MutableSharedFlow<List<CodeReviewCIJob>>()
  override val showJobsDetailsRequests: SharedFlow<List<CodeReviewCIJob>> = _showJobsDetailsRequests

  override fun showJobsDetails() {
    cs.launch {
      val jobs = ciJobs.first()
      _showJobsDetailsRequests.emit(jobs)
    }
  }

  override val resolveConflictsVm: GitLabResolveConflictsLocallyViewModel =
    GitLabResolveConflictsLocallyViewModel(cs, gitRemote, mergeRequest, localRepository)

  private fun GitLabCiJobDTO.convert(): CodeReviewCIJob? {
    val jobUrl: String? = detailedStatus?.detailsPath?.let { url ->
      if (URLUtil.canContainUrl(url)) url
      else "$serverPath$url"
    }
    val status = status?.let { it.toCiState() } ?: return null
    val isRequired = allowFailure?.not() ?: true

    return CodeReviewCIJob(name, status, isRequired, jobUrl)
  }

  private fun GitLabCiJobStatus.toCiState(): CodeReviewCIJobState = when (this) {
    GitLabCiJobStatus.CANCELED,
    GitLabCiJobStatus.FAILED,
      -> CodeReviewCIJobState.FAILED

    GitLabCiJobStatus.MANUAL,
    GitLabCiJobStatus.SKIPPED,
      -> CodeReviewCIJobState.SKIPPED

    GitLabCiJobStatus.CREATED,
    GitLabCiJobStatus.PENDING,
    GitLabCiJobStatus.PREPARING,
    GitLabCiJobStatus.RUNNING,
    GitLabCiJobStatus.SCHEDULED,
    GitLabCiJobStatus.WAITING_FOR_RESOURCE,
      -> CodeReviewCIJobState.PENDING

    GitLabCiJobStatus.SUCCESS -> CodeReviewCIJobState.SUCCESS
  }
}
