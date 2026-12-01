// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.api.data.pullrequest

import com.intellij.collaboration.api.dto.GraphQLCursorPageInfoDTO
import com.intellij.collaboration.api.dto.GraphQLNodesDTO
import com.intellij.diff.util.Side
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.github.api.GithubApiContentHelper
import org.jetbrains.plugins.github.api.data.GHReactable
import org.junit.jupiter.api.Test
import java.util.Date

class GHPullRequestReviewThreadTest {
  @Test
  fun `subjectType defaults to LINE`() {
    val thread = createThread()

    assertThat(thread.subjectType).isEqualTo(GHPullRequestReviewThreadSubjectType.LINE)
  }

  @Test
  fun `subjectType is preserved when deserialized from a GraphQL response`() {
    val thread = createThread(subjectType = GHPullRequestReviewThreadSubjectType.FILE)

    val json = GithubApiContentHelper.toJson(thread, gqlNaming = true)
    val parsed = GithubApiContentHelper.fromJson(json, GHPullRequestReviewThreadDTO::class.java, gqlNaming = true)

    assertThat(parsed.subjectType).isEqualTo(GHPullRequestReviewThreadSubjectType.FILE)
  }

  @Test
  fun `subjectType falls back to LINE when absent in a GraphQL response`() {
    val thread = createThread(subjectType = GHPullRequestReviewThreadSubjectType.FILE)

    // Older GitHub Enterprise servers may not return the field at all.
    val jsonWithoutSubjectType = GithubApiContentHelper.toJson(thread, gqlNaming = true)
      .replace(Regex(""""subjectType"\s*:\s*"[^"]*"\s*,?"""), "")
    val parsed = GithubApiContentHelper.fromJson(jsonWithoutSubjectType, GHPullRequestReviewThreadDTO::class.java, gqlNaming = true)

    assertThat(parsed.subjectType).isEqualTo(GHPullRequestReviewThreadSubjectType.LINE)
  }

  private fun createThread(
    subjectType: GHPullRequestReviewThreadSubjectType = GHPullRequestReviewThreadSubjectType.LINE,
  ): GHPullRequestReviewThreadDTO = GHPullRequestReviewThreadDTO(
    id = "",
    isResolved = false,
    isOutdated = false,
    path = "file.txt",
    subjectType = subjectType,
    side = Side.RIGHT,
    line = null,
    originalLine = null,
    startSide = Side.RIGHT,
    startLine = null,
    originalStartLine = null,
    commentsNodes = GraphQLNodesDTO(
      nodes = listOf(
        GHPullRequestReviewCommentDTO(
          id = "",
          url = "",
          author = null,
          body = "Some text",
          createdAt = Date(),
          reactions = GHReactable.ReactionConnection(
            GraphQLCursorPageInfoDTO("", false, "", false),
          ),
          state = GHPullRequestReviewCommentState.SUBMITTED,
          commit = null,
          originalCommit = null,
          diffHunk = "",
          pullRequestReview = null,
          viewerCanDelete = true,
          viewerCanUpdate = true,
          viewerCanReact = true,
        )
      )),
    viewerCanReply = true,
    viewerCanResolve = true,
    viewerCanUnresolve = true,
  )
}