// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.create.action

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.messages.MessagesService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.GitLabMergeRequestCreateViewModel
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.HeadPushState
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import java.awt.event.ActionEvent
import javax.swing.AbstractAction

internal class GitLabMergeRequestCreateAction(
  private val project: Project,
  private val cs: CoroutineScope,
  private val createVm: GitLabMergeRequestCreateViewModel
) : AbstractAction(GitLabBundle.message("merge.request.create.action.create.text")) {
  init {
    cs.launch {
      combine(
        createVm.isBusy,
        createVm.existingMergeRequest,
        createVm.reviewRequirementsErrorState,
        createVm.branchState,
        createVm.headPushState,
      ) { isBusy, existingMergeRequest, requirementsError, branchState, headPushState ->
        !isBusy && existingMergeRequest == null && requirementsError == null &&
        headPushState != null && headPushState.branchState == branchState
      }.collect {
        isEnabled = it
      }
    }
  }

  override fun actionPerformed(e: ActionEvent?) {
    val headPushState = createVm.headPushState.value?.takeIf { it.branchState == createVm.branchState.value } ?: return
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
