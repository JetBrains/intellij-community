// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.data

import org.jetbrains.plugins.github.api.data.GHActor
import org.jetbrains.plugins.github.api.data.GHCommitHash
import org.jetbrains.plugins.github.api.data.GHReaction
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestReviewCommentState
import java.util.Date

data class GHPRReviewComment(
  val id: String,
  val author: GHActor?,
  val body: String,
  val createdAt: Date,
  val state: GHPullRequestReviewCommentState,
  val commit: GHCommitHash?,
  val originalCommit: GHCommitHash?,
  val diffHunk: String,
  val reviewId: String?,
  val viewerCanDelete: Boolean,
  val viewerCanUpdate: Boolean,
  val viewerCanReact: Boolean,
  val reactions: List<GHReaction>,
)
