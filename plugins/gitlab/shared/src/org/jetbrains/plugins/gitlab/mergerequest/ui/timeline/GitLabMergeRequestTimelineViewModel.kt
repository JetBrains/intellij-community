// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.timeline

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.computationStateFlow
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapDataToModel
import com.intellij.collaboration.async.modelFlow
import com.intellij.collaboration.async.modelState
import com.intellij.collaboration.async.transformConsecutiveSuccesses
import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.util.ChangesSelection
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.mergerequest.GitLabReviewSettings
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabProject
import org.jetbrains.plugins.gitlab.mergerequest.ui.details.GitLabMergeRequestViewModel
import org.jetbrains.plugins.gitlab.ui.GitLabMarkdownToHtmlConverter
import org.jetbrains.plugins.gitlab.ui.GitLabViewModelWithTextCompletion
import org.jetbrains.plugins.gitlab.ui.comment.GitLabNoteEditingViewModel
import org.jetbrains.plugins.gitlab.ui.comment.NewGitLabNoteViewModel
import org.jetbrains.plugins.gitlab.ui.comment.onDoneIn
import java.net.URL

interface GitLabMergeRequestTimelineViewModel : GitLabMergeRequestViewModel {
  val currentUser: GitLabUserDTO
  val showEvents: StateFlow<Boolean>
  val timelineItems: SharedFlow<Result<List<GitLabMergeRequestTimelineItemViewModel>>>
  val isLoading: StateFlow<Boolean>

  val newNoteVm: NewGitLabNoteViewModel?

  val serverUrl: URL

  val diffRequests: Flow<ChangesSelection.Precise>

  fun setShowEvents(show: Boolean)

  companion object {
    @ApiStatus.Internal
    fun create(
      project: Project,
      parentCs: CoroutineScope,
      projectData: GitLabProject,
      settings: GitLabReviewSettings,
      currentUser: GitLabUserDTO,
      mergeRequest: GitLabMergeRequest,
      htmlConverter: GitLabMarkdownToHtmlConverter,
      textCompletionViewModel: GitLabViewModelWithTextCompletion,
    ): GitLabMergeRequestTimelineViewModel =
      LoadAllGitLabMergeRequestTimelineViewModel(project, parentCs, projectData, settings, currentUser, mergeRequest, htmlConverter,
                                                 textCompletionViewModel)
  }
}

private val LOG = logger<GitLabMergeRequestTimelineViewModel>()

internal class LoadAllGitLabMergeRequestTimelineViewModel(
  private val project: Project,
  parentCs: CoroutineScope,
  private val projectData: GitLabProject,
  private val settings: GitLabReviewSettings,
  override val currentUser: GitLabUserDTO,
  private val mergeRequest: GitLabMergeRequest,
  htmlConverter: GitLabMarkdownToHtmlConverter,
  private val textCompletionViewModel: GitLabViewModelWithTextCompletion,
) : GitLabMergeRequestTimelineViewModel {

  private val cs = parentCs.childScope(this::class, Dispatchers.Default)

  override val number: String = "!${mergeRequest.iid}"
  override val author: GitLabUserDTO = mergeRequest.author
  override val title: StateFlow<String> = mergeRequest.details.map { it.title }.map { title ->
    htmlConverter.convertToHtml(title)
  }.modelState(cs, LOG, "")
  override val descriptionHtml: StateFlow<String?> = mergeRequest.details.map { it.description }.map { description ->
    htmlConverter.convertToHtml(description)
  }.modelState(cs, LOG, null)
  override val url: String = mergeRequest.url

  private val _showEvents = MutableStateFlow(settings.showEventsInTimeline)
  override val showEvents: StateFlow<Boolean> = _showEvents.asStateFlow()

  override val timelineItems: SharedFlow<Result<List<GitLabMergeRequestTimelineItemViewModel>>> =
    mergeRequest.createTimelineItemsFlow(showEvents)
      .transformConsecutiveSuccesses {
        mapDataToModel({ it.id }, { createItemVm(it, htmlConverter) }, {})
      }
      .modelFlow(cs, LOG)

  override val isLoading: StateFlow<Boolean> = combine(
    mergeRequest.isLoading,
    timelineItems.withInitial(null)
  ) { mrLoading, timelineItemsResult ->
    mrLoading || timelineItemsResult == null
  }.modelState(cs, LOG, true)

  override val newNoteVm: NewGitLabNoteViewModel? =
    if (mergeRequest.canAddNotes) {
      GitLabNoteEditingViewModel.forNewNote(cs, project, projectData, mergeRequest, currentUser, textCompletionViewModel).apply {
        onDoneIn(cs) {
          text.value = ""
        }
      }
    }
    else {
      null
    }

  override val serverUrl: URL = mergeRequest.serverPath.toURL()

  private val _diffRequests = MutableSharedFlow<ChangesSelection.Precise>()
  override val diffRequests: Flow<ChangesSelection.Precise> = _diffRequests.asSharedFlow()

  override fun setShowEvents(show: Boolean) {
    _showEvents.value = show
    settings.showEventsInTimeline = show
  }

  override fun reloadData() {
    cs.launchNow {
      mergeRequest.reloadData()
    }
  }

  override fun refreshData() {
    cs.launchNow {
      mergeRequest.refreshData()
    }
  }

  /**
   * Load all simple events and discussions and subscribe to user discussions changes
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private fun GitLabMergeRequest.createTimelineItemsFlow(showEventsFlow: Flow<Boolean>): Flow<Result<List<GitLabMergeRequestTimelineItem>>> =
    showEventsFlow.flatMapLatest { showEvents ->
      val simpleEvents: Flow<Result<List<GitLabMergeRequestTimelineItem.Immutable>>> =
        if (!showEvents) {
          flowOf(Result.success(emptyList()))
        }
        else {
          val stateEvents = computationStateFlow(stateEventsChangedSignal.withInitial(Unit)) { loadStateEvents() }
            .mapNotNull { it.result }
          val labelEvents = computationStateFlow(labelEventsChangedSignal.withInitial(Unit)) { loadLabelEvents() }
            .mapNotNull { it.result }
          val milestoneEvents = computationStateFlow(milestoneEventsChangedSignal.withInitial(Unit)) { loadMilestoneEvents() }
            .mapNotNull { it.result }
          combine(stateEvents, labelEvents, milestoneEvents, systemNotes) { stateResult, labelsResult, milesResult, systemNotesResult ->
            val state = stateResult.getOrElse { return@combine Result.failure(it) }
            val labels = labelsResult.getOrElse { return@combine Result.failure(it) }
            val miles = milesResult.getOrElse { return@combine Result.failure(it) }
            val systemNotes = systemNotesResult.getOrElse { return@combine Result.failure(it) }

            Result.success(state.map(GitLabMergeRequestTimelineItem::StateEvent) +
                           labels.map(GitLabMergeRequestTimelineItem::LabelEvent) +
                           miles.map(GitLabMergeRequestTimelineItem::MilestoneEvent) +
                           systemNotes.map(GitLabMergeRequestTimelineItem::SystemNote))
          }
        }

      combine(simpleEvents, discussions, draftNotes) { eventsResult, discussionsResult, draftNotesResult ->
        val events = eventsResult.getOrElse { return@combine Result.failure(it) }
        val discussions = discussionsResult.getOrElse { return@combine Result.failure(it) }
        val draftNotes = draftNotesResult.getOrElse { return@combine Result.failure(it) }.filter { it.discussionId == null }

        val timeline = (events +
                        discussions.map(GitLabMergeRequestTimelineItem::UserDiscussion)
                       ).sortedBy { it.date } + draftNotes.map(GitLabMergeRequestTimelineItem::DraftNote)

        Result.success(timeline)
      }
    }

  private fun CoroutineScope.createItemVm(item: GitLabMergeRequestTimelineItem, htmlConverter: GitLabMarkdownToHtmlConverter)
    : GitLabMergeRequestTimelineItemViewModel =
    when (item) {
      is GitLabMergeRequestTimelineItem.Immutable ->
        GitLabMergeRequestTimelineItemViewModel.Immutable.fromModel(item, htmlConverter)
      is GitLabMergeRequestTimelineItem.UserDiscussion ->
        GitLabMergeRequestTimelineItemViewModel.Discussion(project, cs, projectData, currentUser, mergeRequest, item.discussion, htmlConverter, textCompletionViewModel).also {
          handleDiffRequests(it.diffVm, _diffRequests::emit)
        }
      is GitLabMergeRequestTimelineItem.DraftNote ->
        GitLabMergeRequestTimelineItemViewModel.DraftNote(project, cs, mergeRequest, projectData, item.note, htmlConverter, textCompletionViewModel).also {
          handleDiffRequests(it.diffVm, _diffRequests::emit)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun CoroutineScope.handleDiffRequests(
  diffVm: Flow<GitLabDiscussionDiffViewModel?>,
  handler: suspend (ChangesSelection.Precise) -> Unit
) {
  launch(start = CoroutineStart.UNDISPATCHED) {
    diffVm
      .filterNotNull()
      .flatMapLatest { it.showDiffRequests }
      .collectLatest(handler)
  }
}