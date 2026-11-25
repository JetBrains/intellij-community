// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.timeline

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.combineStates
import com.intellij.collaboration.async.mapScoped
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.mapStatefulToStateful
import com.intellij.collaboration.async.modelState
import com.intellij.collaboration.ui.codereview.timeline.CollapsibleTimelineItemViewModel
import com.intellij.collaboration.ui.codereview.timeline.thread.CodeReviewFoldableThreadViewModel
import com.intellij.collaboration.ui.codereview.timeline.thread.CodeReviewResolvableItemViewModel
import com.intellij.collaboration.util.SingleCoroutineLauncher
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestDiscussion
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabProject
import org.jetbrains.plugins.gitlab.ui.GitLabMarkdownToHtmlConverter
import org.jetbrains.plugins.gitlab.ui.GitLabViewModelWithTextCompletion
import org.jetbrains.plugins.gitlab.ui.comment.GitLabNoteEditingViewModel
import org.jetbrains.plugins.gitlab.ui.comment.GitLabNoteViewModel
import org.jetbrains.plugins.gitlab.ui.comment.GitLabNoteViewModelImpl
import org.jetbrains.plugins.gitlab.ui.comment.NewGitLabNoteViewModel
import java.net.URL

interface GitLabMergeRequestTimelineDiscussionViewModel :
  CodeReviewFoldableThreadViewModel,
  CodeReviewResolvableItemViewModel,
  CollapsibleTimelineItemViewModel {
  val id: String
  val serverUrl: URL

  val author: Flow<GitLabUserDTO>

  val diffVm: StateFlow<GitLabDiscussionDiffViewModel?>

  val mainNote: StateFlow<GitLabNoteViewModel?>
  val replies: StateFlow<List<GitLabNoteViewModel>>

  val replyVm: StateFlow<NewGitLabNoteViewModel?>

  override val collapsible: StateFlow<Boolean>
  override val collapsed: StateFlow<Boolean>
}

private val LOG = logger<GitLabMergeRequestTimelineDiscussionViewModel>()

@OptIn(ExperimentalCoroutinesApi::class)
class GitLabMergeRequestTimelineDiscussionViewModelImpl(
  project: Project,
  parentCs: CoroutineScope,
  projectData: GitLabProject,
  currentUser: GitLabUserDTO,
  private val mr: GitLabMergeRequest,
  private val discussion: GitLabMergeRequestDiscussion,
  htmlConverter: GitLabMarkdownToHtmlConverter,
  textCompletionViewModel: GitLabViewModelWithTextCompletion,
) : GitLabMergeRequestTimelineDiscussionViewModel {

  private val cs = parentCs.childScope(this::class)
  private val taskLauncher = SingleCoroutineLauncher(cs)

  override val mainNote: StateFlow<GitLabNoteViewModel?> = discussion.notes
    .map { it.first() }
    .distinctUntilChangedBy { it.id }
    .mapScoped {
      GitLabNoteViewModelImpl(project, this, projectData, it, flowOf(true), currentUser, htmlConverter, textCompletionViewModel)
    }
    .modelState(cs, LOG, null)

  override val id: String = discussion.id.toString()
  override val serverUrl: URL = mr.serverPath.toURL()
  override val author: Flow<GitLabUserDTO> = mainNote.filterNotNull().map { it.author }

  private val _repliesFolded = MutableStateFlow(true)
  override val repliesFolded: StateFlow<Boolean> = _repliesFolded.asStateFlow()

  override val repliesState: StateFlow<CodeReviewFoldableThreadViewModel.RepliesStateData> = discussion.notes.map { notes ->
    val replies = notes.drop(1)
    CodeReviewFoldableThreadViewModel.RepliesStateData.Default(
      replies.mapTo(mutableSetOf()) { it.author },
      replies.size,
      replies.lastOrNull()?.createdAt
    )
  }.stateIn(cs, SharingStarted.Eagerly, CodeReviewFoldableThreadViewModel.RepliesStateData.Empty)

  override val replies: StateFlow<List<GitLabNoteViewModel>> = discussion.notes
    .map { it.drop(1) }
    .mapStatefulToStateful {
      GitLabNoteViewModelImpl(project, this, projectData, it, flowOf(false), currentUser, htmlConverter, textCompletionViewModel)
    }
    .stateIn(cs, SharingStarted.Lazily, listOf())

  override val isBusy: StateFlow<Boolean> = taskLauncher.busy

  override val isResolved: StateFlow<Boolean> = discussion.resolved
  override val canChangeResolvedState: StateFlow<Boolean> = discussion.resolvable.mapState { it && discussion.resolveAllowed }

  override val collapsible: StateFlow<Boolean> = isResolved

  private val _collapsed: MutableStateFlow<Boolean> = MutableStateFlow(discussion.resolved.value)
  override val collapsed: StateFlow<Boolean> = combineStates(collapsible, _collapsed) { collapsible, collapsed -> collapsible && collapsed }

  override val canCreateReplies: StateFlow<Boolean> = discussion.canAddNotes.stateIn(cs, SharingStarted.Eagerly, false)
  override val replyVm: StateFlow<NewGitLabNoteViewModel?> =
    discussion.canAddNotes.mapScoped { canAddNotes ->
      if (canAddNotes) GitLabNoteEditingViewModel.forReplyNote(this, project, projectData, discussion, currentUser, textCompletionViewModel) else null
    }.stateIn(cs, SharingStarted.Eagerly, null)

  override val diffVm: StateFlow<GitLabDiscussionDiffViewModel?> =
    discussion.notes
      .flatMapLatest { it.firstOrNull()?.position ?: flowOf() }
      .distinctUntilChanged()
      .mapScoped { pos -> pos?.let { GitLabDiscussionDiffViewModelImpl(this, mr, it) } }
      .modelState(cs, LOG, null)

  init {
    cs.launch {
      discussion.resolved.collect {
        setCollapsed(it)
      }
    }
  }

  override fun changeResolvedState() {
    taskLauncher.launch {
      try {
        discussion.changeResolvedState()
      }
      catch (e: Exception) {
        if (e is CancellationException) throw e
        //TODO: handle???
      }
    }
  }

  override fun setCollapsed(collapsed: Boolean) {
    _collapsed.value = collapsed
    if (collapsed) {
      _repliesFolded.value = true
    }
  }

  override fun unfoldReplies() {
    _repliesFolded.value = false
    _collapsed.value = false
    replyVm.value?.requestFocus()
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is GitLabMergeRequestTimelineDiscussionViewModelImpl) return false

    if (id != other.id) return false

    return true
  }

  override fun hashCode(): Int {
    return id.hashCode()
  }
}