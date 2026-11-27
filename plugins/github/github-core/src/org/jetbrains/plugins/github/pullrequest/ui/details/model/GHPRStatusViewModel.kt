// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui.details.model

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.modelFlow
import com.intellij.collaboration.async.modelState
import com.intellij.collaboration.ui.codereview.details.data.CodeReviewCIJob
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewStatusViewModel
import com.intellij.collaboration.util.getOrNull
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import git4idea.remote.GitRemoteUrlCoordinates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequest
import org.jetbrains.plugins.github.pullrequest.GHPRStatisticsCollector
import org.jetbrains.plugins.github.pullrequest.data.GHPRMergeabilityState
import org.jetbrains.plugins.github.pullrequest.data.provider.GHPRDetailsDataProvider
import org.jetbrains.plugins.github.pullrequest.data.provider.mergeabilityStateComputationFlow

interface GHPRStatusViewModel : CodeReviewStatusViewModel {
  val viewerDidAuthor: Boolean

  val isDraft: StateFlow<Boolean>
  val mergeabilityState: StateFlow<GHPRMergeabilityState?>
  val isRestricted: StateFlow<Boolean>
  val requiredApprovingReviewsCount: StateFlow<Int>

  val resolveConflictsVm: GHPRResolveConflictsLocallyViewModel
}

private val LOG = logger<GHPRStatusViewModel>()

class GHPRStatusViewModelImpl(
  parentCs: CoroutineScope,
  private val project: Project,
  remoteUrlCoordinates: GitRemoteUrlCoordinates,
  detailsData: GHPRDetailsDataProvider,
  detailsState: StateFlow<GHPullRequest>,
) : GHPRStatusViewModel {
  private val cs = parentCs.childScope(this::class)

  override val viewerDidAuthor: Boolean = detailsState.value.viewerDidAuthor

  override val isDraft: StateFlow<Boolean> = detailsState.mapState { it.isDraft }

  override val mergeabilityState: StateFlow<GHPRMergeabilityState?> =
    detailsData.mergeabilityStateComputationFlow.mapNotNull { it.getOrNull() }
      .modelState(cs, LOG, null)

  override val hasConflicts: StateFlow<Boolean?>
    get() = resolveConflictsVm.hasConflicts
  override val ciJobs: StateFlow<List<CodeReviewCIJob>> =
    mergeabilityState.mapState { it?.ciJobs ?: emptyList() }

  override val isRestricted: StateFlow<Boolean> = mergeabilityState.mapState { mergeability ->
    mergeability?.isRestricted ?: false
  }

  override val requiredApprovingReviewsCount: StateFlow<Int> = mergeabilityState.mapState { mergeability ->
    mergeability?.requiredApprovingReviewsCount ?: 0
  }

  // TODO: Implement after switching to version 3.2
  override val requiredConversationsResolved: SharedFlow<Boolean> = flowOf(false)
    .modelFlow(cs, LOG)

  private val _showJobsDetailsRequests = MutableSharedFlow<List<CodeReviewCIJob>>()
  override val showJobsDetailsRequests: SharedFlow<List<CodeReviewCIJob>> = _showJobsDetailsRequests

  override fun showJobsDetails() {
    cs.launchNow {
      val jobs = mergeabilityState.filterNotNull().first().ciJobs
      _showJobsDetailsRequests.emit(jobs)
      GHPRStatisticsCollector.logDetailsChecksOpened(project)
    }
  }

  override val resolveConflictsVm: GHPRResolveConflictsLocallyViewModel =
    GHPRResolveConflictsLocallyViewModel(cs, project, remoteUrlCoordinates, detailsData)
}
