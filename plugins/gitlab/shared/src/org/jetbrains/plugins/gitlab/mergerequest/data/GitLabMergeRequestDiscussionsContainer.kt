// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.collaboration.api.page.foldToList
import com.intellij.collaboration.async.AddedLast
import com.intellij.collaboration.async.AllDeleted
import com.intellij.collaboration.async.ListChange
import com.intellij.collaboration.async.LoaderWithMutableCache
import com.intellij.collaboration.async.applyListChange
import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.computationStateFlow
import com.intellij.collaboration.async.mapCatching
import com.intellij.collaboration.async.mapDataToModel
import com.intellij.collaboration.async.mapFiltered
import com.intellij.collaboration.async.modelFlow
import com.intellij.collaboration.async.transformConsecutiveSuccesses
import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.util.asFlow
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gitlab.api.GitLabApi
import org.jetbrains.plugins.gitlab.api.GitLabId
import org.jetbrains.plugins.gitlab.api.GitLabServerMetadata
import org.jetbrains.plugins.gitlab.api.GitLabVersion
import org.jetbrains.plugins.gitlab.api.dto.GitLabDiscussionRestDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabMergeRequestDraftNoteRestDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabNoteRestDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.mergerequest.api.dto.GitLabDiffPositionInput
import org.jetbrains.plugins.gitlab.mergerequest.api.request.addDiffNote
import org.jetbrains.plugins.gitlab.mergerequest.api.request.addDraftNote
import org.jetbrains.plugins.gitlab.mergerequest.api.request.addNote
import org.jetbrains.plugins.gitlab.mergerequest.api.request.getMergeRequestDiscussionsSequence
import org.jetbrains.plugins.gitlab.mergerequest.api.request.getMergeRequestDraftNotesSequence
import org.jetbrains.plugins.gitlab.mergerequest.api.request.submitDraftNotes
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath
import org.jetbrains.plugins.gitlab.util.GitLabStatistics

interface GitLabMergeRequestDiscussionsContainer {
  val discussions: Flow<Result<Collection<GitLabMergeRequestDiscussion>>>
  val systemNotes: Flow<Result<Collection<GitLabNote>>>
  val draftNotes: Flow<Result<Collection<GitLabMergeRequestDraftNote>>>

  val canAddNotes: Boolean
  val canAddDraftNotes: Boolean
  val canAddPositionalDraftNotes: Boolean
  /**
   * if the position of a note can be multiline
   */
  val canAddMultilinePositionalNotes: Boolean

  /**
   * if the position of a note can be multiline in a single commit review
   */
  val canAddMultilinePositionalNotesInCommits: Boolean

  suspend fun addNote(body: String)

  suspend fun addNote(position: GitLabMergeRequestNewDiscussionPosition, body: String)

  suspend fun addDraftNote(body: String)

  suspend fun addDraftNote(position: GitLabMergeRequestNewDiscussionPosition, body: String)

  suspend fun submitDraftNotes()
}

private val LOG = logger<GitLabMergeRequestDiscussionsContainer>()

class GitLabMergeRequestDiscussionsContainerImpl(
  parentCs: CoroutineScope,
  private val project: Project,
  private val api: GitLabApi,
  private val glMetadata: GitLabServerMetadata?,
  private val projectId: String,
  private val projectPath: GitLabProjectPath,
  private val currentUser: GitLabUserDTO,
  private val mr: GitLabMergeRequest,
) : GitLabMergeRequestDiscussionsContainer {

  private val cs = parentCs.childScope(this::class, Dispatchers.Default)


  override val canAddNotes: Boolean = mr.details.value.userPermissions.createNote
  override val canAddDraftNotes: Boolean =
    canAddNotes && (glMetadata != null && GitLabVersion(15, 10) <= glMetadata.version)
  override val canAddPositionalDraftNotes: Boolean =
    canAddNotes && (glMetadata != null && GitLabVersion(16, 3) <= glMetadata.version)
  // There were two bugs in Gitlab api that cause posting failures for multiline comments,
  // https://gitlab.com/gitlab-org/gitlab/-/issues/520794 - affects plain comments, fixed in v17.10
  // https://gitlab.com/gitlab-org/gitlab/-/issues/571619 - affects drafts, fixed in v18.6
  // since one messages can be posted either as a comment or as a draft, we need them both to work with multiline correctly
  override val canAddMultilinePositionalNotes: Boolean =
    canAddNotes && (glMetadata != null && GitLabVersion(18, 6) <= glMetadata.version)
  override val canAddMultilinePositionalNotesInCommits: Boolean =
    canAddMultilinePositionalNotes && (glMetadata != null && GitLabVersion(19, 6) <= glMetadata.version)

  private val reloadRequests = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val refreshRequests = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  private val discussionEvents = MutableSharedFlow<ListChange<GitLabDiscussionRestDTO>>()

  // The sequence is created once and re-walked on reload/refresh, so its per-URI ETag cache is reused.
  private val discussionsSequence = api.rest.getMergeRequestDiscussionsSequence(projectId, mr.iid)
  private val discussionsLoader = LoaderWithMutableCache(cs) { discussionsSequence.asFlow().foldToList() }.apply {
    cs.launch {
      discussionEvents.collect { change ->
        updateLoaded { it.applyListChange(change) }
      }
    }
  }

  private val nonEmptyDiscussionsData: SharedFlow<Result<List<GitLabDiscussionRestDTO>>> by lazy {
    computationStateFlow(discussionsLoader.updatedSignal.withInitial(Unit)) { discussionsLoader.load() }
      .mapNotNull { it.result }
      .mapCatching { discussions -> discussions.filter { it.notes.isNotEmpty() } }
      .modelFlow(cs, LOG)
  }

  override val discussions: Flow<Result<List<GitLabMergeRequestDiscussion>>> by lazy {
    nonEmptyDiscussionsData
      .transformConsecutiveSuccesses {
        mapFiltered { !it.notes.first().system }
          .mapDataToModel(
            GitLabDiscussionRestDTO::id,
            { disc ->
              LoadedGitLabDiscussion(this,
                                     api, glMetadata, projectId, currentUser,
                                     { discussionEvents.emit(it) }, { draftNotesEvents.emit(it) },
                                     mr, disc,
                                     getDiscussionDraftNotes(disc.id),
                                     awardEmojis)
            },
            LoadedGitLabDiscussion::update
          )
      }
      .modelFlow(cs, LOG)
  }

  override val systemNotes: Flow<Result<List<GitLabNote>>> by lazy {
    nonEmptyDiscussionsData
      .transformConsecutiveSuccesses {
        // When one note in a discussion is a system note, all are, so we check the first.
        mapFiltered { it.notes.first().system }
          .map { discussions -> discussions.map { it.notes.first() } }
          .mapDataToModel(
            GitLabNoteRestDTO::id,
            { note -> GitLabSystemNote(note) },
            { } //constant
          )
      }
      .modelFlow(cs, LOG)
  }

  private val draftNotesEvents = MutableSharedFlow<ListChange<GitLabMergeRequestDraftNoteRestDTO>>()

  private val draftNotesLoader: LoaderWithMutableCache<List<GitLabMergeRequestDraftNoteRestDTO>>? =
    if (glMetadata != null && GitLabVersion(15, 9) <= glMetadata.version) {
      val sequence = api.rest.getMergeRequestDraftNotesSequence(projectId, mr.iid)
      LoaderWithMutableCache(cs) { sequence.asFlow().foldToList() }.apply {
        cs.launch {
          draftNotesEvents.collect { change ->
            updateLoaded { it.applyListChange(change) }
          }
        }
      }
    }
    else null

  init {
    // Reload/refresh re-walks the resource (reusing the ETag cache); optimistic changes are overwritten by the next load.
    cs.launch {
      merge(reloadRequests, refreshRequests).collect {
        discussionsLoader.clearCache()
        draftNotesLoader?.clearCache()
      }
    }
  }

  // loading emojis separately is done to reduce complexity of query that loads notes
  private val awardEmojis by lazy {
    GitLabMergeRequestAwardEmojis(cs, api, glMetadata, projectPath, mr.iid, merge(reloadRequests, refreshRequests))
  }

  private val draftNotesData: Flow<Result<List<GitLabMergeRequestDraftNoteRestDTO>>> by lazy {
    val loader = draftNotesLoader
    if (loader == null) {
      flowOf(Result.success(emptyList()))
    }
    else {
      computationStateFlow(loader.updatedSignal.withInitial(Unit)) { loader.load() }
        .mapNotNull { it.result }
        .modelFlow(cs, LOG)
    }
  }

  override val draftNotes: Flow<Result<Collection<GitLabMergeRequestDraftNote>>> by lazy {
    draftNotesData
      .transformConsecutiveSuccesses {
        mapDataToModel(
          GitLabMergeRequestDraftNoteRestDTO::id,
          {
            GitLabMergeRequestDraftNoteImpl(this, api, glMetadata, projectId, mr, { draftNotesEvents.emit(it) }, it, currentUser, canAddMultilinePositionalNotes)
          },
          { update(it) }
        )
      }.modelFlow(cs, LOG)
  }

  private fun getDiscussionDraftNotes(discussionId: GitLabId): Flow<Result<List<GitLabMergeRequestDraftNote>>> {
    // Convert discussion ID down to REST ID as it's safer than converting from REST to GQL
    val discussionRestId = discussionId.guessRestId()
    return draftNotes
      .map { result ->
        result.map { notes ->
          notes.filter { it.discussionId?.guessRestId() == discussionRestId }
        }
      }
  }

  override suspend fun addNote(body: String) {
    withContext(cs.coroutineContext) {
      val newDiscussion = withContext(Dispatchers.IO) {
        api.rest.addNote(projectId, mr.iid, body)
      }

      withContext(NonCancellable) {
        discussionEvents.emit(AddedLast(newDiscussion))
      }
    }
  }

  override suspend fun addNote(position: GitLabMergeRequestNewDiscussionPosition, body: String) {
    withContext(cs.coroutineContext) {
      val newDiscussion = withContext(Dispatchers.IO) {
        api.rest.addDiffNote(projectId, mr.iid, GitLabDiffPositionInput.from(position), canAddMultilinePositionalNotes, body)
      }

      withContext(NonCancellable) {
        discussionEvents.emit(AddedLast(newDiscussion))
      }
    }
  }

  override suspend fun addDraftNote(body: String) {
    withContext(cs.coroutineContext) {
      val newNote = withContext(Dispatchers.IO) {
        api.rest.addDraftNote(projectId, mr.iid, null, canAddMultilinePositionalNotes, body)
      }

      withContext(NonCancellable) {
        draftNotesEvents.emit(AddedLast(newNote))
      }
    }
  }

  override suspend fun addDraftNote(position: GitLabMergeRequestNewDiscussionPosition, body: String) {
    withContext(cs.coroutineContext) {
      val newNote = withContext(Dispatchers.IO) {
        api.rest.addDraftNote(projectId, mr.iid, GitLabDiffPositionInput.from(position), canAddMultilinePositionalNotes, body)
      }

      withContext(NonCancellable) {
        draftNotesEvents.emit(AddedLast(newNote))
      }
    }
  }

  override suspend fun submitDraftNotes() {
    GitLabStatistics.logMrActionExecuted(project, GitLabStatistics.MergeRequestAction.SUBMIT_DRAFT_NOTES)
    withContext(cs.coroutineContext) {
      // Don't do anything if the endpoint is not implemented
      if (glMetadata == null || glMetadata.version < GitLabVersion(15, 11)) {
        return@withContext
      }

      withContext(Dispatchers.IO) {
        api.rest.submitDraftNotes(projectId, mr.iid)
      }
      withContext(NonCancellable) {
        draftNotesEvents.emit(AllDeleted())
        requestDiscussionsRefresh()
      }
    }
  }

  suspend fun requestDiscussionsReload() {
    reloadRequests.emit(Unit)
  }

  suspend fun requestDiscussionsRefresh() {
    refreshRequests.emit(Unit)
  }
}