// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.diff

import com.intellij.collaboration.async.flatMapLatestEach
import com.intellij.collaboration.async.transformConsecutiveSuccesses
import com.intellij.collaboration.ui.codereview.diff.DiffLineLocation
import com.intellij.collaboration.ui.codereview.diff.DiscussionsViewOption
import com.intellij.collaboration.ui.codereview.diff.UnifiedCodeReviewItemPosition
import com.intellij.collaboration.ui.icon.IconsProvider
import com.intellij.collaboration.util.ComputedResult
import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.util.coroutines.childScope
import git4idea.changes.GitBranchComparisonResult
import git4idea.changes.GitTextFilePatchWithHistory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.data.GitLabImageLoader
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepository
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestNewDiscussionPosition
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabNewDiscussionPositionFactory
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabNoteLocation
import org.jetbrains.plugins.gitlab.mergerequest.diff.GitLabMergeRequestDiffViewModel
import org.jetbrains.plugins.gitlab.mergerequest.ui.GitLabInlayDiffDataUtil
import org.jetbrains.plugins.gitlab.mergerequest.ui.details.model.GitLabPersistentMergeRequestChangesViewedState
import org.jetbrains.plugins.gitlab.mergerequest.ui.review.GitLabMergeRequestDiscussionsViewModels
import org.jetbrains.plugins.gitlab.mergerequest.util.GitLabMergeRequestDiscussionUtil
import org.jetbrains.plugins.gitlab.mergerequest.util.toLocations

interface GitLabMergeRequestDiffReviewViewModel {
  val isCumulativeChange: Boolean
  val canAddMultilinePositionalNotes: Boolean
  val canAddMultilineNotesInThisChange: Boolean

  val discussions: StateFlow<ComputedResult<Collection<GitLabMergeRequestDiffDiscussionViewModel>>>
  val draftDiscussions: StateFlow<ComputedResult<Collection<GitLabMergeRequestDiffDraftNoteViewModel>>>
  val newDiscussions: StateFlow<Collection<GitLabMergeRequestDiffNewDiscussionViewModel>>

  val locationsWithDiscussions: StateFlow<Set<DiffLineLocation>>
  val locationsWithNewDiscussions: StateFlow<Set<DiffLineLocation>>

  val avatarIconsProvider: IconsProvider<GitLabUserDTO>
  val imageLoader: GitLabImageLoader

  fun nextComment(focused: String, additionalIsVisible: (String) -> Boolean): String?
  fun nextComment(cursorLocation: UnifiedCodeReviewItemPosition, additionalIsVisible: (String) -> Boolean): String?
  fun previousComment(focused: String, additionalIsVisible: (String) -> Boolean): String?
  fun previousComment(cursorLocation: UnifiedCodeReviewItemPosition, additionalIsVisible: (String) -> Boolean): String?

  fun showDiffAtComment(commentId: String)

  fun requestNewDiscussion(location: GitLabNoteLocation, focus: Boolean)
  fun cancelNewDiscussion(lineLocation: DiffLineLocation)

  fun markViewed()

  companion object {
    @ApiStatus.Internal
    @VisibleForTesting
    fun create(
      project: Project,
      parentCs: CoroutineScope,
      mergeRequest: GitLabMergeRequest,
      localRepository: GitLabLocalRepository,
      parsedChanges: GitBranchComparisonResult,
      diffData: GitTextFilePatchWithHistory,
      change: RefComparisonChange,
      diffVm: GitLabMergeRequestDiffViewModel,
      discussionsContainer: GitLabMergeRequestDiscussionsViewModels,
      discussionsViewOption: StateFlow<DiscussionsViewOption>,
      avatarIconsProvider: IconsProvider<GitLabUserDTO>,
      imageLoader: GitLabImageLoader,
    ): GitLabMergeRequestDiffReviewViewModel =
      GitLabMergeRequestDiffReviewViewModelImpl(project, parentCs, mergeRequest, localRepository, parsedChanges, diffData, change, diffVm,
                                                discussionsContainer, discussionsViewOption, avatarIconsProvider, imageLoader)
  }
}

internal class GitLabMergeRequestDiffReviewViewModelImpl(
  project: Project,
  parentCs: CoroutineScope,
  private val mergeRequest: GitLabMergeRequest,
  private val localRepository: GitLabLocalRepository,
  private val parsedChanges: GitBranchComparisonResult,
  private val diffData: GitTextFilePatchWithHistory,
  private val change: RefComparisonChange,
  private val diffVm: GitLabMergeRequestDiffViewModel,
  private val discussionsContainer: GitLabMergeRequestDiscussionsViewModels,
  discussionsViewOption: StateFlow<DiscussionsViewOption>,
  override val avatarIconsProvider: IconsProvider<GitLabUserDTO>,
  override val imageLoader: GitLabImageLoader
) : GitLabMergeRequestDiffReviewViewModel {
  private val cs = parentCs.childScope(javaClass.name)

  private val persistentChangesViewedState by lazy { project.service<GitLabPersistentMergeRequestChangesViewedState>() }

  override val isCumulativeChange: Boolean = diffData.isCumulative
  override val canAddMultilinePositionalNotes: Boolean = mergeRequest.canAddMultilinePositionalNotes
  override val canAddMultilineNotesInThisChange: Boolean = isCumulativeChange || mergeRequest.canAddMultilinePositionalNotesInCommits

  override val discussions: StateFlow<ComputedResult<Collection<GitLabMergeRequestDiffDiscussionViewModel>>> =
    diffVm.discussions
      .transformConsecutiveSuccesses { GitLabInlayDiffDataUtil.filterInFile(this, change) }
      .stateIn(cs, SharingStarted.Eagerly, ComputedResult.loading())
  override val draftDiscussions: StateFlow<ComputedResult<Collection<GitLabMergeRequestDiffDraftNoteViewModel>>> =
    diffVm.draftDiscussions
      .transformConsecutiveSuccesses { GitLabInlayDiffDataUtil.filterInFile(this, change) }
      .stateIn(cs, SharingStarted.Eagerly, ComputedResult.loading())
  override val newDiscussions: StateFlow<Collection<GitLabMergeRequestDiffNewDiscussionViewModel>> =
    GitLabInlayDiffDataUtil.filterInFile(diffVm.newDiscussions, change).stateIn(cs, SharingStarted.Eagerly, emptyList())

  override val locationsWithDiscussions: StateFlow<Set<DiffLineLocation>> = GitLabMergeRequestDiscussionUtil
    .createDiscussionsPositionsFlow(mergeRequest, discussionsViewOption)
    .toLocations { it.mapToDiffLineLocation(diffData) }
    .stateIn(cs, SharingStarted.Eagerly, emptySet())

  override val locationsWithNewDiscussions: StateFlow<Set<DiffLineLocation>> =
    discussionsContainer.newDiscussions
      .flatMapLatestEach { noteVm ->
        noteVm.position.map { it.position.mapToDiffLineLocation(diffData) }
      }.map { locations -> locations.filterNotNullTo(mutableSetOf()) }
      .stateIn(cs, SharingStarted.Eagerly, emptySet())

  override fun requestNewDiscussion(location: GitLabNoteLocation, focus: Boolean) {
    val position = GitLabNewDiscussionPositionFactory.calcFor(diffData, location).let {
      GitLabMergeRequestDiscussionsViewModels.NewDiscussionPosition(it, location.side)
    }
    discussionsContainer.requestNewDiscussion(position, focus)
  }

  override fun cancelNewDiscussion(lineLocation: DiffLineLocation) {
    val vm = discussionsContainer.newDiscussions.value.find { vm ->
      vm.position.value.position.mapToDiffLineLocation(diffData) == lineLocation
    } ?: return
    discussionsContainer.cancelNewDiscussion(vm)
  }

  override fun markViewed() {
    persistentChangesViewedState.markViewed(mergeRequest, localRepository, parsedChanges, listOf(change), true)
  }

  override fun showDiffAtComment(commentId: String) {
    diffVm.showDiffAtComment(commentId)
  }

  override fun nextComment(focused: String, additionalIsVisible: (String) -> Boolean): String? =
    diffVm.findNextComment(focused, additionalIsVisible)

  override fun nextComment(cursorLocation: UnifiedCodeReviewItemPosition, additionalIsVisible: (String) -> Boolean): String? =
    diffVm.findNextComment(cursorLocation, additionalIsVisible)

  override fun previousComment(focused: String, additionalIsVisible: (String) -> Boolean): String? =
    diffVm.findPreviousComment(focused, additionalIsVisible)

  override fun previousComment(cursorLocation: UnifiedCodeReviewItemPosition, additionalIsVisible: (String) -> Boolean): String? =
    diffVm.findPreviousComment(cursorLocation, additionalIsVisible)
}
