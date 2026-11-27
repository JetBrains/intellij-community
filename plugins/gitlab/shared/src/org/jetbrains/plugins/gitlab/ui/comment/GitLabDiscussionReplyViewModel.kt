// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui.comment

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.mapScoped
import com.intellij.collaboration.async.modelState
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabDiscussion
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabProject
import org.jetbrains.plugins.gitlab.ui.GitLabViewModelWithTextCompletion

interface GitLabDiscussionReplyViewModel {

  val newNoteVm: StateFlow<NewGitLabNoteViewModel?>

  fun startWriting()
  fun stopWriting()
}

class GitLabDiscussionReplyViewModelImpl(
  parentCs: CoroutineScope,
  project: Project,
  currentUser: GitLabUserDTO,
  projectData: GitLabProject,
  discussion: GitLabDiscussion,
  private val textCompletionViewModel: GitLabViewModelWithTextCompletion,
) : GitLabDiscussionReplyViewModel {

  private val cs = parentCs.childScope(this::class)

  private val isWriting = MutableStateFlow(false)
  override val newNoteVm: StateFlow<NewGitLabNoteViewModel?> = isWriting.mapScoped {
    if (!it) return@mapScoped null
    val cs = this
    GitLabNoteEditingViewModel.forReplyNote(cs, project, projectData, discussion, currentUser, textCompletionViewModel).apply {
      onDoneIn(cs) {
        text.value = ""
      }
      requestFocus()
    }
  }.modelState(cs, thisLogger(), null)

  override fun startWriting() {
    isWriting.value = true
  }

  override fun stopWriting() {
    isWriting.value = false
  }
}