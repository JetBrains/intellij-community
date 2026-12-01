// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.github.api.data.pullrequest

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.intellij.collaboration.api.dto.GraphQLFragment
import com.intellij.collaboration.api.dto.GraphQLNodesDTO
import com.intellij.diff.util.Side
import org.jetbrains.plugins.github.api.data.GHNode

@GraphQLFragment("/graphql/fragment/pullRequestReviewThread.graphql")
data class GHPullRequestReviewThreadDTO(
  override val id: String,
  val isResolved: Boolean,
  val isOutdated: Boolean,
  val path: String,
  val subjectType: GHPullRequestReviewThreadSubjectType = GHPullRequestReviewThreadSubjectType.LINE,
  @JsonProperty("diffSide") val side: Side,
  val line: Int?,
  val originalLine: Int?,
  @JsonProperty("startDiffSide") val startSide: Side?,
  val startLine: Int?,
  val originalStartLine: Int?,
  // To be precise: the elements of this list can be null, but should practically never be...
  @JsonProperty("comments") private val commentsNodes: GraphQLNodesDTO<GHPullRequestReviewCommentDTO>,
  val viewerCanReply: Boolean,
  val viewerCanResolve: Boolean,
  val viewerCanUnresolve: Boolean,
) : GHNode(id) {
  @JsonIgnore
  val comments: List<GHPullRequestReviewCommentDTO> = commentsNodes.nodes
}