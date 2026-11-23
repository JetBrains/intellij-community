// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.api.dto

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.intellij.collaboration.api.dto.GraphQLConnectionDTO
import com.intellij.collaboration.api.dto.GraphQLCursorPageInfoDTO
import org.jetbrains.plugins.gitlab.api.GitLabGid
import org.jetbrains.plugins.gitlab.api.GitLabGidData
import org.jetbrains.plugins.gitlab.api.SinceGitLab

@SinceGitLab("12.0")
class GitLabNoteAwardEmojiDTO(
  @JsonProperty("id")
  _id: String,
  awardEmoji: AwardEmojiConnection,
) {
  @JsonIgnore
  val id: GitLabGid = GitLabGidData(_id)

  @JsonIgnore
  val awardEmojis: List<GitLabAwardEmojiDTO> = awardEmoji.nodes

  class AwardEmojiConnection(pageInfo: GraphQLCursorPageInfoDTO, nodes: List<GitLabAwardEmojiDTO>) :
    GraphQLConnectionDTO<GitLabAwardEmojiDTO>(pageInfo, nodes)
}
