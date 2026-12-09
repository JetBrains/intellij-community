// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.create.action

import com.intellij.collaboration.async.combineAndCollect
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.messages.MessagesService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.GitLabMergeRequestCreateViewModel
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.HeadPushState
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import java.awt.event.ActionEvent
import javax.swing.AbstractAction

internal class GitLabMergeRequestCreateAction(
  private val project: Project,
  cs: CoroutineScope,
  private val createVm: GitLabMergeRequestCreateViewModel
) : AbstractAction(GitLabBundle.message("merge.request.create.action.create.text")) {
  init {
    cs.launch {
      combineAndCollect(
        createVm.isBusy,
        createVm.existingMergeRequest.map { it != null },
        createVm.reviewRequirementsErrorState.map { it != null }
      ) { isBusy, isReviewAlreadyExists, errors ->
        isEnabled = !isBusy && !isReviewAlreadyExists && !errors
      }
    }
  }

  override fun actionPerformed(e: ActionEvent?) {
    val headPushState = createVm.findHeadPushState() ?: return
    val newRemoteBranchName = if (headPushState is HeadPushState.NoRemoteBranch) {
      askRemoteBranchName(headPushState.headBranch.name) ?: return
    }
    else null
    createVm.createMergeRequest(headPushState, newRemoteBranchName)
  }

  private fun askRemoteBranchName(suggestedName: String): String? =
    MessagesService.getInstance().showInputDialog(
      project = project,
      parentComponent = null,
      message = GitLabBundle.message("merge.request.create.branch.dialog.message"),
      title = GitLabBundle.message("merge.request.create.branch.dialog.title"),
      icon = null,
      initialValue = suggestedName,
      validator = null,
      selection = null,
      comment = GitLabBundle.message("merge.request.create.branch.dialog.comment"),
    )
}
