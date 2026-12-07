// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.github.pullrequest.data.provider

import com.intellij.collaboration.async.computationStateFlow
import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.util.CodeReviewDomainEntity
import com.intellij.collaboration.util.ComputedResult
import com.intellij.diff.util.Side
import com.intellij.openapi.util.NlsSafe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.plugins.github.api.data.GHPullRequestReviewEvent
import org.jetbrains.plugins.github.api.data.GHUser
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewCommentDTO
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewThreadDTO
import org.jetbrains.plugins.github.api.data.request.GHPullRequestDraftReviewThread
import org.jetbrains.plugins.github.pullrequest.data.GHPullRequestPendingReview
import org.jetbrains.plugins.github.pullrequest.ui.comment.GHPRReviewCommentLocation

@CodeReviewDomainEntity
interface GHPRReviewDataProvider {

  //TODO: move to a shared VM
  val pendingReviewComment: MutableStateFlow<String>

  val pendingReviewNeedsReloadSignal: Flow<Unit>
  val threadsNeedReloadSignal: Flow<Unit>
  val participantsNeedReloadSignal: Flow<Unit>

  suspend fun loadPendingReview(): GHPullRequestPendingReview?
  suspend fun loadThreads(): List<GHPullRequestReviewThreadDTO>

  suspend fun signalPendingReviewNeedsReload()
  suspend fun signalThreadsNeedReload()

  suspend fun createReview(event: GHPullRequestReviewEvent, body: String? = null): GHPullRequestPendingReview

  suspend fun submitReview(reviewId: String, event: GHPullRequestReviewEvent, body: String? = null)

  suspend fun createReview(event: GHPullRequestReviewEvent? = null, body: String? = null,
                           commitSha: String? = null,
                           threads: List<GHPullRequestDraftReviewThread>? = null): GHPullRequestPendingReview

  suspend fun updateReviewBody(reviewId: String, newText: String): @NlsSafe String

  suspend fun deleteReview(reviewId: String)

  fun canComment(): Boolean

  /**
   * Only for cases when the comment is created on the diff of an individual commit and there's an active review.
   */
  suspend fun addComment(
    reviewId: String,
    body: String,
    commitSha: String,
    fileName: String,
    location: GHPRReviewCommentLocation,
  ): GHPullRequestReviewCommentDTO

  suspend fun addComment(replyToCommentId: String, body: String): GHPullRequestReviewCommentDTO

  suspend fun deleteComment(commentId: String)

  suspend fun updateComment(commentId: String, newText: String): GHPullRequestReviewCommentDTO

  suspend fun createThread(
    reviewId: String,
    body: String,
    line: Int,
    side: Side,
    startLine: Int,
    startSide: Side,
    fileName: String,
  ): GHPullRequestReviewThreadDTO

  suspend fun resolveThread(id: String): GHPullRequestReviewThreadDTO

  suspend fun unresolveThread(id: String): GHPullRequestReviewThreadDTO

  fun participantsBatches(): Flow<List<GHUser>>
}

val GHPRReviewDataProvider.pendingReviewComputationFlow: Flow<ComputedResult<GHPullRequestPendingReview?>>
  get() = computationStateFlow(pendingReviewNeedsReloadSignal.withInitial(Unit)) { loadPendingReview() }

val GHPRReviewDataProvider.threadsComputationFlow: Flow<ComputedResult<List<GHPullRequestReviewThreadDTO>>>
  get() = computationStateFlow(threadsNeedReloadSignal.withInitial(Unit)) { loadThreads() }
