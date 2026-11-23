// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.data

import org.jetbrains.plugins.gitlab.api.dto.GitLabAwardEmojiDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO

data class GitLabAwardEmojiDetails(
  val name: String,
  val emoji: String,
  val user: GitLabUserDTO,
) {
  companion object {
    fun fromDto(emojiDTO: GitLabAwardEmojiDTO, emojiMap: Map<String, String>): GitLabAwardEmojiDetails {
      return GitLabAwardEmojiDetails(
        emojiDTO.name,
        emojiMap[emojiDTO.name] ?: ":${emojiDTO.name}:",
        emojiDTO.user
      )
    }
  }
}