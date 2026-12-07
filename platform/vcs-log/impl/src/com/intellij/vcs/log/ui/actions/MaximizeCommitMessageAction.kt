// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.ui.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsNotifier
import com.intellij.vcs.log.CommitId
import com.intellij.vcs.log.VcsLogBundle
import com.intellij.vcs.log.VcsLogDataKeys
import com.intellij.vcs.log.impl.VcsLogNavigationUtil.jumpToCommit
import com.intellij.vcs.log.ui.VcsLogInternalDataKeys
import com.intellij.vcs.log.ui.VcsLogNotificationIdsHolder
import com.intellij.vcs.log.ui.details.commit.CommitMessagePopup
import com.intellij.vcs.log.ui.frame.CommitPresentationUtil
import com.intellij.vcs.log.ui.frame.VcsLogCommitSelectionListenerForDetails
import com.intellij.vcs.log.ui.table.VcsLogGraphTable
import com.intellij.vcs.log.ui.table.getCommitId

private val LOG = logger<MaximizeCommitMessageAction>()

/**
 * Shows the messages of the commits selected in the log table in a popup.
 * The popup shows at most [VcsLogCommitSelectionListenerForDetails.MAX_COMMITS_TO_LOAD] of them.
 * The popup scrolls to the commit of the details panel that owns the toolbar button.
 * Without the panel, the popup scrolls to the lead selected commit of the log table.
 */
internal class MaximizeCommitMessageAction : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val withinLogUi = e.getData(VcsLogInternalDataKeys.LOG_UI_EX) != null
    val hasSelection = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION)?.rows?.isNotEmpty() == true
    e.presentation.isEnabledAndVisible = e.project != null && withinLogUi && hasSelection
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val selection = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION) ?: return
    val logData = e.getData(VcsLogInternalDataKeys.LOG_DATA) ?: return
    val logUi = e.getData(VcsLogInternalDataKeys.LOG_UI_EX) ?: return
    val selectedCommitCount = selection.rows.size
    if (selectedCommitCount == 0) return

    val focusedCommit = e.getData(VcsLogInternalDataKeys.COMMIT_DETAILS_PANEL)?.commitPresentation?.commitId
                        ?: e.getData(VcsLogInternalDataKeys.VCS_LOG_GRAPH_TABLE)?.getLeadSelectedCommitId()

    val ids = selection.ids.take(VcsLogCommitSelectionListenerForDetails.MAX_COMMITS_TO_LOAD)
    logData.miniDetailsGetter.loadCommitsData(ids, { commits ->
      if (project.isDisposed || commits.isEmpty()) return@loadCommitsData
      val presentations = commits.map { CommitPresentationUtil.buildPresentation(project, it, mutableSetOf()) }
      val navigate = { commitId: CommitId ->
        logUi.jumpToCommit(commitId.hash, commitId.root, false, true)
        Unit
      }
      CommitMessagePopup.createPopup(project, presentations, navigate, selectedCommitCount, focusedCommit)
        .showCenteredInCurrentWindow(project)
    }, { handleDetailsLoadingError(project, it) }, null)
  }
}

private fun VcsLogGraphTable.getLeadSelectedCommitId(): CommitId? {
  val leadRow = selectionModel.leadSelectionIndex
  if (leadRow < 0 || !isRowSelected(leadRow)) return null
  return model.getCommitId(leadRow)
}

private fun handleDetailsLoadingError(project: Project, error: Throwable) {
  LOG.warn("Could not load commit details", error)
  val message = VcsLogBundle.message("vcs.log.error.could.not.load.commit.details", error.message)
  VcsNotifier.getInstance(project).notifyError(VcsLogNotificationIdsHolder.LOAD_COMMIT_DETAILS_ERROR, "", message)
}
