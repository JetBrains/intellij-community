// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.github.pullrequest.data.service

import com.intellij.diff.util.Side
import kotlinx.coroutines.flow.Flow
import org.jetbrains.plugins.github.api.data.GHPullRequestReviewEvent
import org.jetbrains.plugins.github.api.data.GHUser
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestPendingReviewDTO
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReview
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewCommentDTO
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewThreadDTO
import org.jetbrains.plugins.github.api.data.request.GHPullRequestDraftReviewThread
import org.jetbrains.plugins.github.pullrequest.data.GHPRIdentifier

interface GHPRReviewService {
  fun canComment(): Boolean

  suspend fun loadPendingReview(pullRequestId: GHPRIdentifier): GHPullRequestPendingReviewDTO?

    suspend fun loadReviewThreads(pullRequestId: GHPRIdentifier): List<GHPullRequestReviewThreadDTO>

  suspend fun createReview(pullRequestId: GHPRIdentifier,
                           event: GHPullRequestReviewEvent? = null,
                           body: String? = null,
                           commitSha: String? = null,
                           threads: List<GHPullRequestDraftReviewThread>? = null): GHPullRequestPendingReviewDTO

  suspend fun submitReview(pullRequestId: GHPRIdentifier, reviewId: String, event: GHPullRequestReviewEvent, body: String?)

  suspend fun updateReviewBody(reviewId: String, newText: String): GHPullRequestReview

  suspend fun deleteReview(pullRequestId: GHPRIdentifier, reviewId: String)

    suspend fun addComment(
      pullRequestId: GHPRIdentifier,
      reviewId: String,
      replyToCommentId: String,
      body: String,
    ): GHPullRequestReviewCommentDTO

    suspend fun addComment(
      reviewId: String,
      body: String,
      commitSha: String,
      fileName: String,
      diffLine: Int,
    ): GHPullRequestReviewCommentDTO

    suspend fun addThread(
      reviewId: String,
      body: String,
      line: Int,
      side: Side,
      startLine: Int,
      startSide: Side,
      fileName: String,
    ): GHPullRequestReviewThreadDTO

  suspend fun deleteComment(pullRequestId: GHPRIdentifier, commentId: String): GHPullRequestPendingReviewDTO

    suspend fun updateComment(pullRequestId: GHPRIdentifier, commentId: String, newText: String): GHPullRequestReviewCommentDTO

    suspend fun resolveThread(pullRequestId: GHPRIdentifier, id: String): GHPullRequestReviewThreadDTO

    suspend fun unresolveThread(pullRequestId: GHPRIdentifier, id: String): GHPullRequestReviewThreadDTO

  fun getReviewParticipantsBatchesFlow(pullRequestId: GHPRIdentifier): Flow<List<GHUser>>
}
