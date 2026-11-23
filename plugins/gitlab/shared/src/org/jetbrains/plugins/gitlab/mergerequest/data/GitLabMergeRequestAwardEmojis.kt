// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.withInitial
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gitlab.api.GitLabApi
import org.jetbrains.plugins.gitlab.api.GitLabRestId
import org.jetbrains.plugins.gitlab.api.GitLabServerMetadata
import org.jetbrains.plugins.gitlab.api.GitLabVersion
import org.jetbrains.plugins.gitlab.data.GitLabAwardEmojiDetails
import org.jetbrains.plugins.gitlab.mergerequest.api.request.loadMergeRequestNotesAwardEmoji
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath

private val LOG = logger<GitLabMergeRequestAwardEmojis>()

/**
 * Holds the award emojis of all notes of a merge request
 */
class GitLabMergeRequestAwardEmojis(
  cs: CoroutineScope,
  private val api: GitLabApi,
  private val glMetadata: GitLabServerMetadata?,
  private val projectPath: GitLabProjectPath,
  private val mrIid: String,
  loadRequests: Flow<Unit>,
) {
  private val state = MutableStateFlow<Map<String, List<GitLabAwardEmojiDetails>>>(emptyMap())

  init {
    cs.launch {
      loadRequests.withInitial(Unit).collectLatest {
        try {
          state.value = loadAwardEmojisByNoteId()
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("Failed to load award emojis", e)
        }
      }
    }
  }

  private suspend fun loadAwardEmojisByNoteId(): Map<String, List<GitLabAwardEmojiDetails>> {
    if (glMetadata == null || glMetadata.version < GitLabVersion(16, 1)) return emptyMap()
    val emojiMap = service<GitLabEmojiService>().emojiMap.await()
    val notesWithEmojis = withContext(Dispatchers.IO) {
      api.graphQL.loadMergeRequestNotesAwardEmoji(projectPath, mrIid)
    }
    return notesWithEmojis.associate { note ->
      note.id.guessRestId() to note.awardEmojis.map { GitLabAwardEmojiDetails.fromDto(it, emojiMap) }
    }
  }

  fun getNoteAwardEmojis(noteId: GitLabRestId): StateFlow<List<GitLabAwardEmojiDetails>> =
    state.mapState { it[noteId.restId].orEmpty() }

  /**
   * Sets the award emoji [name] of the user [userId] on the note [noteId] to [awardedEmoji].
   * A `null` [awardedEmoji] removes it.
   */
  fun updateNoteAwardEmoji(
    noteId: GitLabRestId,
    name: String,
    userId: String,
    awardedEmoji: GitLabAwardEmojiDetails?,
  ) {
    state.update { emojisByNoteId ->
      val otherEmojis = emojisByNoteId[noteId.restId].orEmpty().filterNot { it.name == name && it.user.id == userId }
      emojisByNoteId + (noteId.restId to if (awardedEmoji != null) otherEmojis + awardedEmoji else otherEmojis)
    }
  }
}
