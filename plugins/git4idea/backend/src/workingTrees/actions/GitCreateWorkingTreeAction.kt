// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.workingTrees.actions

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.vcs.git.actions.GitSingleRefActions
import com.intellij.vcs.git.actions.branch.GitBranchActionToBeWrapped
import com.intellij.vcs.git.branch.GitGroupBranchDataKeys
import com.intellij.vcs.git.branch.popup.GitBranchesPopupKeys
import com.intellij.vcs.git.icons.GitIcons
import git4idea.GitBranch
import git4idea.GitReference
import git4idea.GitTag
import git4idea.actions.branch.GitBranchActionsDataKeys
import git4idea.branch.GitBranchUtil
import git4idea.i18n.GitBundle
import git4idea.repo.GitRepository
import git4idea.workingTrees.GitCreateWorkingTreeService
import git4idea.workingTrees.GitWorkingTreesService
import git4idea.workingTrees.GitWorktreeSupportStatus
import git4idea.workingTrees.ui.GitWorkingTreesContentProvider
import git4idea.workingTrees.ui.actions.GitWorkingTreeTabActionsDataKeys
import javax.swing.Icon

internal class GitCreateWorkingTreeAction : GitBranchActionToBeWrapped, DumbAwareAction() {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = GitGroupBranchDataKeys.getSettingsProject(e)
    val status = GitWorkingTreesService.getWorktreeSupportStatus(project)
    if (status is GitWorktreeSupportStatus.Unsupported) {
      e.presentation.isEnabledAndVisible = false
      return
    }
    val explicitRefFromCtx = e.getData(GitSingleRefActions.SELECTED_REF_DATA_KEY)
    if (explicitRefFromCtx != null && explicitRefFromCtx !is GitBranch && explicitRefFromCtx !is GitTag) {
      e.presentation.isEnabledAndVisible = false
      return
    }

    e.presentation.isVisible = true
    e.presentation.icon = computeIcon(e)
    val contextRepository = resolveContextRepository(e, status)
    if (contextRepository != null && contextRepository.isFresh) {
      e.presentation.isEnabled = false
      e.presentation.description = GitBundle.message("action.Git.CreateNewWorkingTree.disabled.fresh.description")
      return
    }
    e.presentation.isEnabled = true

    val affectedCandidates = if (contextRepository == null && project != null) findAffectedCandidates(e, project) else null
    val localBranchFromContext = getRefFromContext(e, listOfNotNull(contextRepository).ifEmpty { affectedCandidates.orEmpty() }, explicitRefFromCtx)
    if (localBranchFromContext == null) {
      e.presentation.text = GitBundle.message("action.Git.CreateNewWorkingTree.text")
      e.presentation.description = GitBundle.message("action.Git.CreateNewWorkingTree.description")
    }
    else {
      val refName = localBranchFromContext.name
      val text = GitBundle.message("action.Git.CreateNewWorkingTree.from.branch.text", refName)
      e.presentation.setText(text, false)

      val description = if (localBranchFromContext is GitTag) {
        GitBundle.message("action.Git.CreateNewWorkingTree.from.tag.description", refName)
      }
      else {
        GitBundle.message("action.Git.CreateNewWorkingTree.from.branch.description", refName)
      }
      e.presentation.description = description
    }
  }

  private fun computeIcon(e: AnActionEvent): Icon? {
    return when (e.place) {
      GitWorkingTreesContentProvider.GIT_WORKING_TREE_TOOLWINDOW_TAB_TOOLBAR -> AllIcons.General.Add
      "popup@GitBranchesPopup.TopLevel.Branch.Actions", ActionPlaces.ACTION_SEARCH -> GitIcons.Worktree
      else -> null
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = GitGroupBranchDataKeys.getSettingsProject(e) ?: return
    val status = GitWorkingTreesService.getWorktreeSupportStatus(project)
    val contextRepository = resolveContextRepository(e, status)
    if (contextRepository != null && contextRepository.isFresh) return
    val affectedCandidates = if (contextRepository == null) findAffectedCandidates(e, project) else null
    val refFromContext = getRefFromContext(e, listOfNotNull(contextRepository).ifEmpty { affectedCandidates.orEmpty() })

    // When creating from a specific ref, the ref belongs to a specific repository, so no switching is offered.
    // When the context names several repositories, such as HEAD of a project row of the branches tree, the dialog offers
    // those only. Otherwise the dialog lets the user pick/switch the target repository among all worktree-capable ones.
    val candidates = when {
      refFromContext != null && contextRepository != null -> listOf(contextRepository)
      affectedCandidates != null -> affectedCandidates
      else -> GitWorkingTreesService.findWorktreeCapableRepositories(project)
    }
    val initialRepository = contextRepository
                            ?: affectedCandidates?.let { affected -> GitBranchUtil.guessWidgetRepository(project, e.dataContext)?.takeIf { it in affected } }
                            ?: candidates.firstOrNull() ?: return

    val openAfterCreation = e.getData(GitBranchesPopupKeys.OPEN_CREATED_WORKTREE) ?: true

    GitCreateWorkingTreeService.getInstance()
      .collectDataAndCreateWorkingTree(initialRepository, refFromContext, e.place, candidates, openAfterCreation)
  }

  private fun resolveContextRepository(e: AnActionEvent, status: GitWorktreeSupportStatus): GitRepository? =
    e.getData(GitWorkingTreeTabActionsDataKeys.CURRENT_REPOSITORY)
    ?: e.getData(GitBranchActionsDataKeys.SELECTED_REPOSITORY)
    ?: (status as? GitWorktreeSupportStatus.SingleRepository)?.repository

  /**
   * The worktree-capable repositories of [GitBranchActionsDataKeys.AFFECTED_REPOSITORIES] when the context names several
   * of them and no single one, else `null`. A linked working tree of the context stands for its repository, as in
   * [GitWorkingTreesService.findWorktreeCapableRepositories].
   */
  private fun findAffectedCandidates(e: AnActionEvent, project: Project): List<GitRepository>? {
    val affected = e.getData(GitBranchActionsDataKeys.AFFECTED_REPOSITORIES)?.takeIf { it.size > 1 } ?: return null
    val commonGitDirs = affected.mapTo(HashSet()) { it.repositoryFiles.commonGitDir.path }
    return GitWorkingTreesService.findWorktreeCapableRepositories(project)
      .filter { it.repositoryFiles.commonGitDir.path in commonGitDirs }
      .ifEmpty { null }
  }

  /** With [GitBranchActionsDataKeys.USE_CURRENT_BRANCH], the current branch of [repositories] when they all have the same one. */
  private fun getRefFromContext(
    e: AnActionEvent,
    repositories: List<GitRepository>,
    explicitRefFromCtx: GitReference? = e.getData(GitSingleRefActions.SELECTED_REF_DATA_KEY),
  ): GitReference? {
    val ref = when {
      explicitRefFromCtx != null -> explicitRefFromCtx
      e.getData(GitBranchActionsDataKeys.USE_CURRENT_BRANCH) == true -> repositories.map { it.currentBranch }.distinct().singleOrNull()
      else -> null
    }
    return if (ref is GitBranch || ref is GitTag) ref else null
  }
}
