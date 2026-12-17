// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.dvcs.DvcsUtil
import com.intellij.dvcs.branch.GroupingKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys.SELECTED_ITEMS
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.vcs.git.actions.GitSingleRefActions
import git4idea.actions.branch.GitBranchActionsDataKeys
import git4idea.branch.GitBranchUtil
import git4idea.repo.GitRemote
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import org.jetbrains.annotations.VisibleForTesting
import javax.swing.event.TreeSelectionListener
import javax.swing.tree.TreePath

internal class BranchesDashboardTreeController(
  private val project: Project,
  private val selectionHandler: BranchesDashboardTreeSelectionHandler,
  private val model: BranchesDashboardTreeModel,
  private val tree: BranchesTreeComponent,
) : UiDataProvider, BranchesDashboardTreeSelectionHandler by selectionHandler {

  var showOnlyMy: Boolean by model::showOnlyMy

  init {
    val treeSelectionListener = TreeSelectionListener {
      if (!tree.isShowing) return@TreeSelectionListener

      when (selectionHandler.selectionAction) {
        BranchesDashboardTreeSelectionHandler.SelectionAction.FILTER -> updateLogBranchFilter()
        BranchesDashboardTreeSelectionHandler.SelectionAction.NAVIGATE ->
          tree.getSelection().getLogNavigatable(::guessWidgetRepository)?.let { logNavigatableSelection ->
            selectionHandler.navigateTo(logNavigatableSelection, false)
          }
        null -> return@TreeSelectionListener
      }
    }
    tree.addTreeSelectionListener(treeSelectionListener)
  }

  fun updateLogBranchFilter() {
    val treeSelection = tree.getSelection()
    val selectedFilters = treeSelection.selectedBranchFilters
    // A ref of a project row stands for the repositories of its project only, as a ref of a repository row does. So refs
    // of one project filter the log by the roots of the project too, see [DefaultBranchDashboardFilteringLogic].
    // The log filter cannot pair a ref with the repositories of its project, it shows each selected ref in each filtered
    // root. So refs of several projects filter the log by their names only, as refs of the flat tree do.
    val inOneProject = treeSelection.selectedProjectGroups.size == 1
    val repositories =
      if (repositoryGroupingEnabled() || inOneProject) treeSelection.repositoriesOfSelectedBranches + treeSelection.selectedHeadRepositories
      else emptySet()

    selectionHandler.filterBy(selectedFilters, repositories)
  }

  fun navigateLogToRef(selection: VcsLogNavigatable) {
    selectionHandler.navigateTo(selection, true)
  }

  fun getSelectedRemotes(): Map<GitRepository, Set<GitRemote>> {
    val selectedRemotes = tree.getSelection().selectedRemotes
    if (selectedRemotes.isEmpty()) return emptyMap()

    val allRepositories = GitRepositoryManager.getInstance(project).repositories
    val result = hashMapOf<GitRepository, MutableSet<GitRemote>>()
    selectedRemotes.forEach { selectedRemote ->
      // A remote stands for the repository of its repository row, else for the repositories of its project row.
      val repositories = selectedRemote.repository?.let(::listOf) ?: selectedRemote.projectGroup?.repositories ?: allRepositories
      repositories.forEach { repository ->
        repository.remotes.find { it.name == selectedRemote.remoteName }?.let { remote ->
          result.getOrPut(repository) { hashSetOf() }.add(remote)
        }
      }
    }

    return result
  }

  /** The repository of the branch widget, the one of the file of the editor. HEAD of a project row prefers it. */
  @RequiresEdt
  private fun guessWidgetRepository(): GitRepository? = GitBranchUtil.guessWidgetRepository(project, DvcsUtil.getSelectedFile(project))

  private fun repositoryGroupingEnabled(): Boolean = model.groupingConfig[GroupingKey.GROUPING_BY_REPOSITORY] ?: false

  override fun uiDataSnapshot(sink: DataSink) {
    sink[BRANCHES_UI_CONTROLLER] = this
    snapshotSelectionActionsKeys(sink, tree.selectionPaths)
  }

  companion object {
    /**
     * Note that at the moment [GitBranchActionsDataKeys] are used only for single ref actions.
     * In other actions [GIT_BRANCHES_TREE_SELECTION] is used
     *
     * Also see [com.intellij.vcs.git.branch.popup.GitDefaultBranchesPopupStep.Companion.createDataContext]
     */
    @VisibleForTesting
    internal fun snapshotSelectionActionsKeys(sink: DataSink, selectionPaths: Array<TreePath>?) {
      val selection = BranchesTreeSelection(selectionPaths)

      sink[GIT_BRANCHES_TREE_SELECTION] = selection
      sink[SELECTED_ITEMS] = selectionPaths

      val selectedNode = selection.selectedNodes.singleOrNull() ?: return
      val selectedDescriptor = selectedNode.getNodeDescriptor()
      if (selection.headSelected) {
        sink[GitBranchActionsDataKeys.USE_CURRENT_BRANCH] = true
        val headRepositories = (selectedDescriptor as? BranchNodeDescriptor.Head)?.repositories
        if (headRepositories != null) {
          sink[GitBranchActionsDataKeys.AFFECTED_REPOSITORIES] = headRepositories
          sink[GitBranchActionsDataKeys.SELECTED_REPOSITORY] = headRepositories.singleOrNull()
        }
      }

      val selectedRef = selectedDescriptor as? BranchNodeDescriptor.Ref ?: return
      sink[GitSingleRefActions.SELECTED_REF_DATA_KEY] = selectedRef.refInfo.ref

      val selectedRepositories = BranchesTreeSelection.getSelectedRepositories(selectedNode)
      sink[GitBranchActionsDataKeys.AFFECTED_REPOSITORIES] = selectedRepositories
      sink[GitBranchActionsDataKeys.SELECTED_REPOSITORY] = selectedRepositories.singleOrNull()
    }

    /**
     * Hides the keys of [snapshotSelectionActionsKeys] from the parent components.
     * Use it in a component that is not the tree, but shares a data provider with the tree.
     */
    internal fun hideSelectionActionsKeys(sink: DataSink) {
      sink.setNull(BRANCHES_UI_CONTROLLER)
      sink.setNull(GIT_BRANCHES_TREE_SELECTION)
      sink.setNull(SELECTED_ITEMS)
      sink.setNull(GitBranchActionsDataKeys.USE_CURRENT_BRANCH)
      sink.setNull(GitSingleRefActions.SELECTED_REF_DATA_KEY)
      sink.setNull(GitBranchActionsDataKeys.AFFECTED_REPOSITORIES)
      sink.setNull(GitBranchActionsDataKeys.SELECTED_REPOSITORY)
    }
  }
}
