// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui.comment

import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.mapStateInNow
import com.intellij.collaboration.async.stateFlowOf
import com.intellij.collaboration.async.stateInNow
import com.intellij.collaboration.ui.FocusableViewModel
import com.intellij.collaboration.ui.codereview.timeline.thread.CodeReviewTrackableItemViewModel
import com.intellij.collaboration.util.getOrNull
import com.intellij.openapi.project.Project
import com.intellij.platform.util.coroutines.childScope
import com.intellij.util.asSafely
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import org.jetbrains.annotations.Nls
import org.jetbrains.plugins.gitlab.api.GitLabId
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestDraftNote
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestNote
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestNotePositionMapping
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabNote
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabProject
import org.jetbrains.plugins.gitlab.mergerequest.data.MutableGitLabNote
import org.jetbrains.plugins.gitlab.mergerequest.ui.emoji.GitLabReactionsViewModel
import org.jetbrains.plugins.gitlab.mergerequest.ui.emoji.GitLabReactionsViewModelImpl
import org.jetbrains.plugins.gitlab.ui.GitLabMarkdownToHtmlConverter
import org.jetbrains.plugins.gitlab.ui.GitLabViewModelWithTextCompletion
import java.net.URL
import java.util.Date

interface GitLabNoteViewModel : CodeReviewTrackableItemViewModel, FocusableViewModel {
  val id: GitLabId
  override val trackingId: String get() = id.toString()
  val author: GitLabUserDTO
  val createdAt: Date?
  val isDraft: Boolean
  val serverUrl: URL

  val discussionState: StateFlow<GitLabDiscussionStateContainer>

  val actionsVm: GitLabNoteAdminActionsViewModel?
  val reactionsVm: GitLabReactionsViewModel?

  val body: StateFlow<@Nls String>
  val bodyHtml: StateFlow<@Nls String>
}

class GitLabNoteViewModelImpl(
  project: Project,
  parentCs: CoroutineScope,
  projectData: GitLabProject,
  note: GitLabNote,
  isMainNote: Flow<Boolean>,
  currentUser: GitLabUserDTO,
  htmlConverter: GitLabMarkdownToHtmlConverter,
  textCompletionViewModel: GitLabViewModelWithTextCompletion,
) : GitLabNoteViewModel {
  private val cs = parentCs.childScope(javaClass.name)

  override val id: GitLabId = note.id
  override val trackingId: String = id.toString()
  override val author: GitLabUserDTO = note.author
  override val createdAt: Date? = note.createdAt
  override val isDraft: Boolean = note is GitLabMergeRequestDraftNote
  override val serverUrl: URL = projectData.projectCoordinates.serverPath.toURL()

  override val actionsVm: GitLabNoteAdminActionsViewModel? =
    if (note is MutableGitLabNote && note.canAdmin) GitLabNoteAdminActionsViewModelImpl(cs, project, projectData, note, textCompletionViewModel) else null
  override val reactionsVm: GitLabReactionsViewModel? =
    if (note is GitLabMergeRequestNote && note.canReact) GitLabReactionsViewModelImpl(cs, projectData, note, currentUser) else null

  override val body: StateFlow<String> = note.body
  override val bodyHtml: StateFlow<String> = body.mapStateInNow(cs) {
    htmlConverter.convertToHtml(it)
  }

  override val discussionState: StateFlow<GitLabDiscussionStateContainer> = isMainNote.map {
    if (it) {
      val outdated = note.asSafely<GitLabMergeRequestNote>()?.positionMapping?.mapState { mappingResult ->
        val mapping = mappingResult.getOrNull()
        mapping is GitLabMergeRequestNotePositionMapping.Outdated || mapping is GitLabMergeRequestNotePositionMapping.Obsolete
      } ?: stateFlowOf(false)
      GitLabDiscussionStateContainer(note.resolved, outdated)
    }
    else {
      GitLabDiscussionStateContainer.DEFAULT
    }
  }.stateInNow(cs, GitLabDiscussionStateContainer.DEFAULT)

  private val _focusRequestsChannel = Channel<Unit>(1, BufferOverflow.DROP_OLDEST)
  override val focusRequests: Flow<Unit> get() = _focusRequestsChannel.receiveAsFlow()

  override fun requestFocus() {
    _focusRequestsChannel.trySend(Unit)
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is GitLabNoteViewModelImpl) return false

    if (id != other.id) return false

    return true
  }

  override fun hashCode(): Int {
    return id.hashCode()
  }
}