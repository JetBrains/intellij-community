// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.github.pullrequest.data.provider

import com.intellij.collaboration.async.BatchesLoader
import com.intellij.collaboration.async.LoaderWithMutableCache
import com.intellij.diff.util.Side
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diff.impl.patch.PatchHunkUtil
import com.intellij.openapi.diff.impl.patch.TextFilePatch
import com.intellij.platform.util.coroutines.childScope
import com.intellij.util.messages.MessageBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.github.api.data.GHPullRequestReviewEvent
import org.jetbrains.plugins.github.api.data.GHReaction
import org.jetbrains.plugins.github.api.data.GHUser
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestPendingReviewDTO
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewCommentDTO
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewThreadDTO
import org.jetbrains.plugins.github.api.data.request.GHPullRequestDraftReviewThread
import org.jetbrains.plugins.github.pullrequest.data.GHPRIdentifier
import org.jetbrains.plugins.github.pullrequest.data.GHPRReviewComment
import org.jetbrains.plugins.github.pullrequest.data.GHPRReviewThread
import org.jetbrains.plugins.github.pullrequest.data.GHPullRequestPendingReview
import org.jetbrains.plugins.github.pullrequest.data.GHReactionsService
import org.jetbrains.plugins.github.pullrequest.data.service.GHPRReviewService
import org.jetbrains.plugins.github.pullrequest.ui.comment.GHPRReviewCommentLocation

private val LOG = logger<GHPRReviewDataProviderImpl>()

internal class GHPRReviewDataProviderImpl(
  parentCs: CoroutineScope,
  private val reviewService: GHPRReviewService,
  private val reactionsService: GHReactionsService,
  private val changesProvider: GHPRChangesDataProvider,
  private val pullRequestId: GHPRIdentifier,
  private val messageBus: MessageBus,
) : GHPRReviewDataProvider {

  private val cs = parentCs.childScope(javaClass.name)

  override val pendingReviewComment: MutableStateFlow<String> = MutableStateFlow("")

  override fun canComment() = reviewService.canComment()

  private val threadsLoader = LoaderWithMutableCache(cs) {
    val threads = reviewService.loadReviewThreads(pullRequestId)
    val reactions = reactionsService.loadReactions(threads.flatMap { it.comments }.map { it.id })
    threads.map { it.toModel(reactions) }
  }
  override val threadsNeedReloadSignal = threadsLoader.updatedSignal

  override suspend fun loadThreads(): List<GHPRReviewThread> = threadsLoader.load()

  override suspend fun signalThreadsNeedReload() {
    threadsLoader.clearCache()
    refreshParticipants()
  }

  private val reviewLoader = LoaderWithMutableCache(cs) { reviewService.loadPendingReview(pullRequestId)?.toModel() }
  override val pendingReviewNeedsReloadSignal = reviewLoader.updatedSignal

  override suspend fun loadPendingReview(): GHPullRequestPendingReview? = reviewLoader.load()
  override suspend fun signalPendingReviewNeedsReload() = reviewLoader.clearCache()

  private val _participantsNeedReloadSignal =
    MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  override val participantsNeedReloadSignal: Flow<Unit> = _participantsNeedReloadSignal.asSharedFlow()

  private val participantsBatchesLoader = BatchesLoader(cs, reviewService.getReviewParticipantsBatchesFlow(pullRequestId))

  override fun participantsBatches(): Flow<List<GHUser>> {
    return participantsBatchesLoader.getBatches()
  }

  private fun refreshParticipants() {
    participantsBatchesLoader.cancel()
    _participantsNeedReloadSignal.tryEmit(Unit)
  }

  // TODO: load created threads and add to the loaded
  override suspend fun createReview(
    event: GHPullRequestReviewEvent?,
    body: String?,
    commitSha: String?,
    threads: List<GHPullRequestDraftReviewThread>?,
  ): GHPullRequestPendingReview {
    val review = reviewService.createReview(pullRequestId, event, body, commitSha, threads).toModel()
    withContext(NonCancellable) {
      if (event == null) {
        reviewLoader.overrideResult(review)
      }
      if (!threads.isNullOrEmpty()) {
        signalThreadsNeedReload()
      }
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewsChanged()
    }
    return review
  }

  override suspend fun createReview(event: GHPullRequestReviewEvent, body: String?): GHPullRequestPendingReview {
    val review = reviewService.createReview(pullRequestId, event, body).toModel()
    withContext(NonCancellable) {
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewsChanged()
    }
    return review
  }

  // TODO: change loaded threads statuses
  override suspend fun submitReview(reviewId: String, event: GHPullRequestReviewEvent, body: String?) {
    reviewService.submitReview(pullRequestId, reviewId, event, body)
    withContext(NonCancellable) {
      signalPendingReviewNeedsReload()
      signalThreadsNeedReload()
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewsChanged()
    }
  }

  // TODO: remove loaded threads
  override suspend fun deleteReview(reviewId: String) {
    reviewService.deleteReview(pullRequestId, reviewId)
    withContext(NonCancellable) {
      updateReview(reviewId) { null }
      signalThreadsNeedReload()
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewsChanged()
    }
  }

  override suspend fun updateReviewBody(reviewId: String, newText: String): String {
    val review = reviewService.updateReviewBody(reviewId, newText)
    withContext(NonCancellable) {
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewUpdated(reviewId, newText)
    }
    return review.body
  }

  override suspend fun addComment(
    reviewId: String,
    body: String,
    commitSha: String,
    fileName: String,
    location: GHPRReviewCommentLocation,
  ): GHPRReviewComment {
    /*
    The GraphQL threads API doesn't allow specifying the commit
    (https://docs.github.com/en/graphql/reference/input-objects#addpullrequestreviewthreadinput)
    The REST commits API doesn't allow specifying the review ID and fails when there's a draft review.
    (https://docs.github.com/en/rest/pulls/comments?apiVersion=2022-11-28#create-a-review-comment-for-a-pull-request)

    So the only way to do that reliably is to use a super-old deprecated way of passing so-called "position" to GQL comments API
    (https://docs.github.com/en/graphql/reference/input-objects#addpullrequestreviewcommentinput)

    Position is the index of the line in the raw diff between the merge base and the commit.
    */
    val patch = changesProvider.loadPatchFromMergeBase(commitSha, fileName)
    check(patch != null && patch is TextFilePatch) { "Cannot find diff between $commitSha and merge base" }
    val locationInDiff = location.side to location.lineIdx
    val position = PatchHunkUtil.findDiffFileLineIndex(patch, locationInDiff) ?: error("Can't map file line to diff")
    val comment = reviewService.addComment(reviewId, body, commitSha, fileName, position)
    withContext(NonCancellable) {
      updateReview(reviewId) { it.copy(commentsCount = it.commentsCount + 1) }
      signalThreadsNeedReload()
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewsChanged()
    }
    return comment.toModel()
  }

  // TODO: add comment to a loaded thread
  override suspend fun addComment(replyToCommentId: String, body: String): GHPRReviewComment {
    val reviewId = loadPendingReview()?.id
    val comment = if (reviewId == null) {
      // not having a review will produce a security error
      val review = reviewService.createReview(pullRequestId)
      val comment = reviewService.addComment(pullRequestId, review.id, replyToCommentId, body)
      reviewService.submitReview(pullRequestId, review.id, GHPullRequestReviewEvent.COMMENT, null)
      comment
    }
    else {
      val comment = reviewService.addComment(pullRequestId, reviewId, replyToCommentId, body)
      withContext(NonCancellable) {
        updateReview(reviewId) { it.copy(commentsCount = it.commentsCount + 1) }
      }
      comment
    }
    withContext(NonCancellable) {
      signalThreadsNeedReload()
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewsChanged()
    }
    return comment.toModel()
  }

  override suspend fun deleteComment(commentId: String) {
    val commentReview = reviewService.deleteComment(pullRequestId, commentId)
    withContext(NonCancellable) {
      // if deleted from current pending review, potentially clear the review
      updateReview(commentReview.id) { commentReview.takeIf { (it.comments.totalCount ?: 0) > 0 }?.toModel() }
      updateThreads { removeComment(it, commentId) }
      signalPendingReviewNeedsReload()
    }
  }

  override suspend fun updateComment(commentId: String, newText: String): GHPRReviewComment {
    val comment = reviewService.updateComment(pullRequestId, commentId, newText)
    val reactions = mutableListOf<GHReaction>()
    withContext(NonCancellable) {
      updateThreads { threads ->
        threads.flatMap { it.comments }.find { it.id == commentId }?.reactions?.let { reactions.addAll(it) }
        updateCommentBody(threads, commentId, comment.body)
      }
    }
    return comment.toModel(reactions)
  }

  override suspend fun createThread(
    reviewId: String,
    body: String,
    line: Int,
    side: Side,
    startLine: Int,
    startSide: Side,
    fileName: String,
  )
    : GHPRReviewThread {
    try {
      val thread = reviewService.addThread(reviewId, body, line, side, startLine, startSide, fileName).toModel(reactions = emptyMap())
      withContext(NonCancellable) {
        updateThreads { it + thread }
        updateReview(reviewId) { it.copy(commentsCount = it.commentsCount + 1) }
      }
      return thread
    }
    finally {
      messageBus.syncPublisher(GHPRDataOperationsListener.TOPIC).onReviewsChanged()
    }
  }

  override suspend fun resolveThread(id: String): GHPRReviewThread =
    replaceThread(reviewService.resolveThread(pullRequestId, id))

  override suspend fun unresolveThread(id: String): GHPRReviewThread =
    replaceThread(reviewService.unresolveThread(pullRequestId, id))

  private suspend fun replaceThread(thread: GHPullRequestReviewThreadDTO): GHPRReviewThread = withContext(NonCancellable) {
    var replaced = thread.toModel()
    updateThreads { threads ->
      threads.map { loaded ->
        if (loaded.id != thread.id) return@map loaded
        thread.toModel(loaded.comments.associate { it.id to it.reactions }).also { replaced = it }
      }
    }
    replaced
  }

  private suspend fun updateReview(updater: (GHPullRequestPendingReview?) -> GHPullRequestPendingReview?) {
    reviewLoader.updateLoaded {
      try {
        updater(it)
      }
      catch (e: Exception) {
        LOG.warn("Failed to update pending review data after mutation", e)
        it
      }
    }
  }

  private suspend fun updateReview(reviewId: String, updater: (GHPullRequestPendingReview) -> GHPullRequestPendingReview?) {
    updateReview { if (it?.id == reviewId) updater(it) else it }
  }

  private suspend fun updateThreads(updater: (List<GHPRReviewThread>) -> List<GHPRReviewThread>) {
    threadsLoader.updateLoaded {
      try {
        updater(it)
      }
      catch (e: Exception) {
        LOG.warn("Failed to update review threads data after mutation", e)
        it
      }
    }
  }
}

@VisibleForTesting
internal fun GHPullRequestPendingReviewDTO.toModel(): GHPullRequestPendingReview =
  GHPullRequestPendingReview(id, state, comments.totalCount)

private fun GHPullRequestReviewThreadDTO.toModel(reactions: Map<String, List<GHReaction>> = emptyMap()): GHPRReviewThread =
  GHPRReviewThread(
    id = id,
    isResolved = isResolved,
    isOutdated = isOutdated,
    path = path,
    subjectType = subjectType,
    side = side,
    line = line,
    originalLine = originalLine,
    startSide = startSide,
    startLine = startLine,
    originalStartLine = originalStartLine,
    comments = comments.map { it.toModel(reactions[it.id].orEmpty()) },
    viewerCanReply = viewerCanReply,
    viewerCanResolve = viewerCanResolve,
    viewerCanUnresolve = viewerCanUnresolve,
  )

private fun GHPullRequestReviewCommentDTO.toModel(reactions: List<GHReaction> = emptyList()): GHPRReviewComment =
  GHPRReviewComment(
    id = id,
    author = author,
    body = body,
    createdAt = createdAt,
    state = state,
    commit = commit,
    originalCommit = originalCommit,
    diffHunk = diffHunk,
    reviewId = reviewId,
    viewerCanDelete = viewerCanDelete,
    viewerCanUpdate = viewerCanUpdate,
    viewerCanReact = viewerCanReact,
    reactions = reactions,
  )

private fun updateCommentBody(threads: List<GHPRReviewThread>, commentId: String, newBody: String) =
  threads.map {
    it.copy(comments = it.comments.map { comment ->
      if (comment.id == commentId) comment.copy(body = newBody) else comment
    })
  }

private fun removeComment(
  threads: List<GHPRReviewThread>,
  commentId: String,
): List<GHPRReviewThread> = threads.mapNotNull {
  val comments = it.comments.filter { comment -> comment.id != commentId }
  if (comments.isEmpty())
    null
  else
    it.copy(comments = comments)
}