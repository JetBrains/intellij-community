// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.data.provider

import com.intellij.collaboration.api.dto.GraphQLNodesDTO
import com.intellij.diff.util.Side
import com.intellij.util.messages.MessageBus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyAll
import io.mockk.coVerifySequence
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.jetbrains.plugins.github.api.data.GHReaction
import org.jetbrains.plugins.github.api.data.GHReactionContent
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestPendingReviewDTO
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewCommentDTO
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewCommentState
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewState
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewThreadDTO
import org.jetbrains.plugins.github.pullrequest.data.GHPRIdentifier
import org.jetbrains.plugins.github.pullrequest.data.GHReactionsService
import org.jetbrains.plugins.github.pullrequest.data.service.GHPRReviewService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Date

private val PR_ID = GHPRIdentifier("id", 0)
private const val THREAD_ID = "thread"

//TODO: test threads
class GHPRReviewDataProviderImplTest {

  private val reviewService = mockk<GHPRReviewService>(relaxUnitFun = true)
  private val reactionsService = mockk<GHReactionsService> {
    coEvery { loadReactions(any()) } returns emptyMap()
  }
  private val listener = mockk<GHPRDataOperationsListener>(relaxUnitFun = true)
  private val messageBus = mockk<MessageBus> {
    every { syncPublisher(GHPRDataOperationsListener.TOPIC) } returns listener
  }

  private fun TestScope.createProvider(): GHPRReviewDataProvider =
    GHPRReviewDataProviderImpl(backgroundScope, reviewService, reactionsService, mockk(), PR_ID, messageBus)

  private fun createPendingReview(id: String, comments: List<GHPullRequestReviewCommentDTO>): GHPullRequestPendingReviewDTO =
    GHPullRequestPendingReviewDTO(id, GHPullRequestReviewState.PENDING, GHPullRequestPendingReviewDTO.CommentCount(comments.size))

  @Test
  fun testCachingReviewLoad() = runTest {
    coEvery { reviewService.loadPendingReview(eq(PR_ID)) } returns createPendingReview("", listOf(mockk()))
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()

    val prv = createProvider()
    val result = prv.loadPendingReview()
    assertEquals(prv.loadPendingReview(), result)

    coVerifyAll {
      reviewService.loadPendingReview(PR_ID)
      @Suppress("UnusedFlow")
      reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID))
    }
  }

  @Test
  fun testCreateAndSubmitReview() = runTest {
    coEvery { reviewService.loadPendingReview(eq(PR_ID)) } returns null
    coEvery { reviewService.createReview(eq(PR_ID), any(), any(), any(), any()) } returns createPendingReview("", listOf(mockk()))
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()

    val prv = createProvider()
    prv.createReview(mockk(), "test")
    coVerify { reviewService.createReview(eq(PR_ID), any(), any(), any(), any()) }

    assertEquals(prv.loadPendingReview(), null)
    coVerifyAll {
      reviewService.createReview(eq(PR_ID), any(), any(), any(), any())
      reviewService.loadPendingReview(PR_ID)
      @Suppress("UnusedFlow")
      reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID))
    }
    confirmVerified(reviewService)
  }

  @Test
  fun testCreatePendingReviewImmediateUpdate() = runTest {
    val result = createPendingReview("", listOf(mockk()))
    coEvery { reviewService.createReview(eq(PR_ID), any(), any(), any(), any()) } returns result
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()

    val prv = createProvider()
    prv.createReview(null, "test")

    coVerifyAll {
      reviewService.createReview(eq(PR_ID), any(), any(), any(), any())
      listener.onReviewsChanged()
      @Suppress("UnusedFlow")
      reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID))
    }

    assertEquals(result.toModel(), prv.loadPendingReview())
    confirmVerified(reviewService)
  }

  @Test
  fun testDeleteReviewUpdatedImmediately() = runTest {
    val reviewDto = createPendingReview("REVIEW", listOf(mockk()))

    coEvery { reviewService.loadPendingReview(eq(PR_ID)) } returns reviewDto
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()

    val prv = createProvider()
    // fill cache
    prv.loadPendingReview()
    prv.deleteReview(reviewDto.id)
    assertEquals(null, prv.loadPendingReview())

    coVerifySequence {
      @Suppress("UnusedFlow")
      reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID))
      reviewService.loadPendingReview(eq(PR_ID))
      reviewService.deleteReview(eq(PR_ID), eq(reviewDto.id))
      listener.onReviewsChanged()
    }
  }

  @Test
  fun testUpdateReviewBody() = runTest {
    val reviewId = "REVIEW"
    val text = "test"

    coEvery { reviewService.updateReviewBody(eq(reviewId), eq(text)) } returns mockk(relaxed = true)
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()

    val prv = createProvider()
    prv.updateReviewBody(reviewId, text)

    coVerifySequence {
      @Suppress("UnusedFlow")
      reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID))
      reviewService.updateReviewBody(eq(reviewId), eq(text))
      listener.onReviewUpdated(eq(reviewId), eq(text))
    }
  }

  @Test
  fun testCachingThreadsLoad() = runTest {
    coEvery { reviewService.loadReviewThreads(PR_ID) } returns emptyList()
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()

    val prv = createProvider()
    val result = prv.loadThreads()
    assertEquals(prv.loadThreads(), result)
    assertEquals(prv.loadThreads(), result)

    coVerifyAll {
      reviewService.loadReviewThreads(PR_ID)
      @Suppress("UnusedFlow")
      reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID))
    }
  }

  @Test
  fun testThreadsLoadWithCommentReactions() = runTest {
    val reaction = GHReaction(GHReactionContent.HEART, null)
    coEvery { reviewService.loadReviewThreads(PR_ID) } returns listOf(createThread(commentIds = listOf("comment", "other")))
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()
    coEvery { reactionsService.loadReactions(listOf("comment", "other")) } returns mapOf("comment" to listOf(reaction))

    val prv = createProvider()
    val comments = prv.loadThreads().single().comments

    assertEquals(listOf(reaction), comments.single { it.id == "comment" }.reactions)
    assertEquals(emptyList<GHReaction>(), comments.single { it.id == "other" }.reactions)
  }

  @Test
  fun testResolveThreadKeepsCommentReactions() = runTest {
    val reaction = GHReaction(GHReactionContent.HEART, null)
    coEvery { reviewService.loadReviewThreads(PR_ID) } returns listOf(createThread(isResolved = false))
    coEvery { reviewService.resolveThread(PR_ID, THREAD_ID) } returns createThread(isResolved = true)
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()
    coEvery { reactionsService.loadReactions(listOf("comment")) } returns mapOf("comment" to listOf(reaction))

    val prv = createProvider()
    prv.loadThreads()
    val resolved = prv.resolveThread(THREAD_ID)

    assertEquals(true, resolved.isResolved)
    assertEquals(listOf(reaction), resolved.comments.single().reactions)
    assertEquals(listOf(resolved), prv.loadThreads())
  }

  @Test
  fun testUpdateCommentKeepsCommentReactions() = runTest {
    val reaction = GHReaction(GHReactionContent.HEART, null)
    coEvery { reviewService.loadReviewThreads(PR_ID) } returns listOf(createThread())
    coEvery { reviewService.updateComment(PR_ID, "comment", "new") } returns createComment("comment", body = "new")
    coEvery { reviewService.getReviewParticipantsBatchesFlow(eq(PR_ID)) } returns mockk()
    coEvery { reactionsService.loadReactions(listOf("comment")) } returns mapOf("comment" to listOf(reaction))

    val prv = createProvider()
    prv.loadThreads()
    val updated = prv.updateComment("comment", "new")

    assertEquals("new", updated.body)
    assertEquals(listOf(reaction), updated.reactions)
    assertEquals(listOf(updated), prv.loadThreads().single().comments)
  }

  private fun createThread(isResolved: Boolean = false, commentIds: List<String> = listOf("comment")): GHPullRequestReviewThreadDTO =
    GHPullRequestReviewThreadDTO(
      id = THREAD_ID,
      isResolved = isResolved,
      isOutdated = false,
      path = "file.txt",
      side = Side.RIGHT,
      line = 1,
      originalLine = 1,
      startSide = null,
      startLine = null,
      originalStartLine = null,
      commentsNodes = GraphQLNodesDTO(commentIds.map { createComment(it) }),
      viewerCanReply = true,
      viewerCanResolve = !isResolved,
      viewerCanUnresolve = isResolved,
    )

  private fun createComment(id: String, body: String = ""): GHPullRequestReviewCommentDTO =
    GHPullRequestReviewCommentDTO(
      id = id,
      url = "",
      author = null,
      body = body,
      createdAt = Date(0),
      state = GHPullRequestReviewCommentState.SUBMITTED,
      commit = null,
      originalCommit = null,
      diffHunk = "",
      pullRequestReview = null,
      viewerCanDelete = true,
      viewerCanUpdate = true,
      viewerCanReact = true,
    )
}