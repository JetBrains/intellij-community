// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui.details.model

import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.ui.Either
import com.intellij.collaboration.util.getOrNull
import com.intellij.dvcs.repo.Repository
import com.intellij.openapi.project.Project
import git4idea.remote.GitRemoteUrlCoordinates
import git4idea.remote.hosting.GitRemoteBranchesUtil
import git4idea.remote.hosting.findFirstRemoteBranchTrackedByCurrent
import git4idea.remote.hosting.infoFlow
import git4idea.remote.hosting.isInCurrentHistory
import git4idea.remote.hosting.ui.BaseOrHead
import git4idea.remote.hosting.ui.BaseOrHead.Base
import git4idea.remote.hosting.ui.BaseOrHead.Head
import git4idea.remote.hosting.ui.ResolveConflictsLocallyCoordinates
import git4idea.remote.hosting.ui.ResolveConflictsLocallyViewModel
import git4idea.remote.hosting.ui.ResolveConflictsLocallyViewModelUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import org.jetbrains.plugins.github.api.GHRepositoryCoordinates
import org.jetbrains.plugins.github.pullrequest.data.provider.GHPRDetailsDataProvider
import org.jetbrains.plugins.github.pullrequest.data.provider.detailsComputationFlow
import org.jetbrains.plugins.github.pullrequest.data.provider.mergeabilityStateComputationFlow
import org.jetbrains.plugins.github.pullrequest.ui.details.model.GHPRBranchesViewModel.Companion.getBaseRemoteDescriptor
import org.jetbrains.plugins.github.pullrequest.ui.details.model.GHPRBranchesViewModel.Companion.getHeadRemoteDescriptor
import org.jetbrains.plugins.github.pullrequest.ui.details.model.GHPRResolveConflictsLocallyError.AlreadyResolvedLocally
import org.jetbrains.plugins.github.pullrequest.ui.details.model.GHPRResolveConflictsLocallyError.DetailsNotLoaded
import org.jetbrains.plugins.github.pullrequest.ui.details.model.GHPRResolveConflictsLocallyError.MergeInProgress
import org.jetbrains.plugins.github.pullrequest.ui.details.model.GHPRResolveConflictsLocallyError.RepositoryNotFound

typealias GHPRResolveConflictsLocallyViewModel = ResolveConflictsLocallyViewModel<GHPRResolveConflictsLocallyError>

private val REPO_MERGING_STATES = setOf(Repository.State.REBASING, Repository.State.MERGING)

fun GHPRResolveConflictsLocallyViewModel(
  parentCs: CoroutineScope,
  project: Project,
  remoteUrlCoordinates: GitRemoteUrlCoordinates,
  detailsData: GHPRDetailsDataProvider,
): GHPRResolveConflictsLocallyViewModel = ResolveConflictsLocallyViewModelUtil.createIn(
  parentCs, project, remoteUrlCoordinates.repository,
  hasConflicts =
    detailsData.mergeabilityStateComputationFlow
      .filter { !it.isInProgress }
      .map { it.getOrNull()?.hasConflicts },
  requestOrError =
    combine(
      remoteUrlCoordinates.repository.isInCurrentHistory(
        rev = detailsData.detailsComputationFlow.mapNotNull { it.getOrNull() }.map { it.baseRefOid }
      ).map { it ?: false }.withInitial(false),
      detailsData.detailsComputationFlow, remoteUrlCoordinates.repository.infoFlow()
    ) { isBaseInHistory, detailsResult, repoState ->
      if (repoState.state in REPO_MERGING_STATES) return@combine Either.left(MergeInProgress)

      val details = detailsResult.getOrNull() ?: return@combine Either.left(DetailsNotLoaded)

      val headRemoteDescriptor = details.getHeadRemoteDescriptor(remoteUrlCoordinates)
                                 ?: return@combine Either.left(RepositoryNotFound(Head))
      val baseRemoteDescriptor = details.getBaseRemoteDescriptor(remoteUrlCoordinates)
                                 ?: return@combine Either.left(RepositoryNotFound(Base))

      val currentRemoteBranch = repoState.findFirstRemoteBranchTrackedByCurrent()
      if (currentRemoteBranch != null && isBaseInHistory &&
          currentRemoteBranch.nameForRemoteOperations == details.headRefName &&
          currentRemoteBranch.remote == GitRemoteBranchesUtil.findRemote(remoteUrlCoordinates.repository, headRemoteDescriptor))
        return@combine Either.left(AlreadyResolvedLocally)

      Either.right(
        ResolveConflictsLocallyCoordinates(headRemoteDescriptor, details.headRefName, baseRemoteDescriptor, details.baseRefName)
      )
    },
  initialRequestOrErrorState = Either.left(DetailsNotLoaded)
)

sealed interface GHPRResolveConflictsLocallyError {
  data object AlreadyResolvedLocally : GHPRResolveConflictsLocallyError
  data object MergeInProgress : GHPRResolveConflictsLocallyError
  data object DetailsNotLoaded : GHPRResolveConflictsLocallyError
  data class RepositoryNotFound(val baseOrHead: BaseOrHead) : GHPRResolveConflictsLocallyError
  data class RemoteNotFound(val baseOrHead: BaseOrHead, val coordinates: GHRepositoryCoordinates) : GHPRResolveConflictsLocallyError
}