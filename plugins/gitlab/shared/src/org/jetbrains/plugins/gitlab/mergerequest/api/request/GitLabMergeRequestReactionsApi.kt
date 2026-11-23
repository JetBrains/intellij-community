// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.api.request

import com.intellij.collaboration.api.data.asParameters
import com.intellij.collaboration.api.dto.GraphQLConnectionDTO
import com.intellij.collaboration.api.dto.GraphQLCursorPageInfoDTO
import com.intellij.collaboration.api.page.ApiPageUtil
import com.intellij.collaboration.api.page.foldToList
import kotlinx.coroutines.flow.map
import org.jetbrains.plugins.gitlab.api.GitLabApi
import org.jetbrains.plugins.gitlab.api.GitLabGQLQuery
import org.jetbrains.plugins.gitlab.api.SinceGitLab
import org.jetbrains.plugins.gitlab.api.dto.GitLabAwardEmojiDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabGraphQLMutationResultDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabNoteAwardEmojiDTO
import org.jetbrains.plugins.gitlab.api.runQuery
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath

@SinceGitLab("16.1")
suspend fun GitLabApi.GraphQL.loadMergeRequestNotesAwardEmoji(
  projectPath: GitLabProjectPath,
  mrIid: String,
): List<GitLabNoteAwardEmojiDTO> =
  ApiPageUtil.createGQLPagesFlow { page ->
    val parameters = page.asParameters() + mapOf(
      "projectId" to projectPath.fullPath(),
      "mriid" to mrIid,
    )
    runQuery<NoteAwardEmojiConnection>(GitLabGQLQuery.GET_MERGE_REQUEST_NOTES_AWARD_EMOJI, parameters,
                                       "project", "mergeRequest", "notes")
  }.map { it.nodes }.foldToList()

private class NoteAwardEmojiConnection(pageInfo: GraphQLCursorPageInfoDTO, nodes: List<GitLabNoteAwardEmojiDTO>) :
  GraphQLConnectionDTO<GitLabNoteAwardEmojiDTO>(pageInfo, nodes)

@SinceGitLab("13.2")
suspend fun GitLabApi.GraphQL.toggleAwardEmoji(
  noteGid: String,
  name: String,
): AwardEmojiTogglePayload? {
  val parameters = mapOf(
    "noteId" to noteGid,
    "name" to name,
  )
  return runQuery<AwardEmojiTogglePayload>(GitLabGQLQuery.AWARD_EMOJI_TOGGLE, parameters, "awardEmojiToggle")
}

class AwardEmojiTogglePayload(
  awardEmoji: GitLabAwardEmojiDTO?,
  val toggledOn: Boolean,
  errors: List<String>?,
) : GitLabGraphQLMutationResultDTO<GitLabAwardEmojiDTO>(errors) {
  override val value: GitLabAwardEmojiDTO? = awardEmoji
}