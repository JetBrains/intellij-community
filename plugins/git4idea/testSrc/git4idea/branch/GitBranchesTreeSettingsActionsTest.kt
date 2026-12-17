// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import com.intellij.dvcs.branch.GroupingKey
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.vcs.git.actions.GitSingleRefActions
import com.intellij.vcs.git.branch.GitGroupBranchDataKeys
import git4idea.GitLocalBranch
import git4idea.GitReference
import git4idea.actions.branch.GitBranchActionsDataKeys
import git4idea.actions.ref.GitSingleRefAction
import git4idea.branch.GitBranchesTreeTestContext.Companion.branchInfo
import git4idea.config.GitVcsSettings
import git4idea.repo.GitRepository
import git4idea.test.MockGitRepository
import git4idea.ui.branch.GitBranchManager
import git4idea.ui.branch.dashboard.BranchInfo
import git4idea.ui.branch.dashboard.BranchNodeDescriptor
import git4idea.ui.branch.dashboard.BranchTreeNode
import git4idea.ui.branch.dashboard.BranchesDashboardActions
import git4idea.ui.branch.dashboard.BranchesDashboardTreeController
import git4idea.ui.branch.dashboard.BranchesDashboardTreeModel
import git4idea.ui.branch.dashboard.BranchesDashboardTreeSelectionHandler
import git4idea.ui.branch.dashboard.BranchesTreeComponent
import git4idea.ui.branch.dashboard.BranchesTreeModelBase
import git4idea.ui.branch.dashboard.BranchesTreeSelection
import git4idea.ui.branch.dashboard.GIT_BRANCHES_TREE_SELECTION
import git4idea.ui.branch.dashboard.VcsLogNavigatable
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.tree.TreePath

/** The Git Log of a workspace shows the tree of the host project, while the project of the event is the active member. */
@TestApplication
internal class GitBranchesTreeSettingsActionsTest {
  private val hostFixture = projectFixture()
  private val memberFixture = projectFixture()

  @Test
  fun `test group by directory changes the settings of the tree`() =
    checkToggle("git.branches.group.by.directory") { it.branchSettings.isGroupingEnabled(GroupingKey.GROUPING_BY_DIRECTORY) }

  @Test
  fun `test group by repository changes the settings of the tree`() =
    checkToggle("git.branches.group.by.repository") { it.branchSettings.isGroupingEnabled(GroupingKey.GROUPING_BY_REPOSITORY) }

  @Test
  fun `test show tags changes the settings of the tree`() = checkToggle("git.branches.show.tags") { it.showTags() }

  @Test
  fun `test toggle favorite changes the favorites of the tree`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val host = hostFixture.get()
    val member = memberFixture.get()
    val repository = MockGitRepository(host, LightVirtualFile("repo"))
    val node = BranchTreeNode(BranchNodeDescriptor.Branch(branchInfo(GitLocalBranch("feature"), repositories = listOf(repository))))
    val selection = BranchesTreeSelection(arrayOf(TreePath(node)))
    val context = DataContext { dataId ->
      when (dataId) {
        CommonDataKeys.PROJECT.name -> member
        GIT_BRANCHES_TREE_SELECTION.name -> selection
        else -> null
      }
    }
    val action = BranchesDashboardActions.ToggleFavoriteAction()

    ActionUtil.performAction(action, AnActionEvent.createEvent(action, context, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null))

    assertThat(host.service<GitBranchManager>().isFavorite(GitBranchType.LOCAL, repository, "feature"))
      .describedAs("The tree reads the favorites of the host").isTrue()
    assertThat(member.service<GitBranchManager>().isFavorite(GitBranchType.LOCAL, repository, "feature"))
      .describedAs("The active member keeps its favorites").isFalse()
  }

  @Test
  fun `test the branches panel keeps the project of the frame`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val host = hostFixture.get()
    val member = memberFixture.get()
    val controller = BranchesDashboardTreeController(host, TestSelectionHandler, TestTreeModel, BranchesTreeComponent(host))
    val frameContext = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink -> sink[CommonDataKeys.PROJECT] = member }

    val panelContext = CustomizedDataContext.withSnapshot(frameContext) { sink -> DataSink.uiDataSnapshot(sink, controller) }

    assertThat(panelContext.getData(CommonDataKeys.PROJECT))
      .describedAs("The tree gives its project with SETTINGS_PROJECT, not with PROJECT").isSameAs(member)
  }

  @Test
  fun `test the actions of the tree work with the project of the tree`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val host = hostFixture.get()
    val member = memberFixture.get()
    val repository = MockGitRepository(host, LightVirtualFile("repo"))
    val branch = GitLocalBranch("feature")
    val node = BranchTreeNode(BranchNodeDescriptor.Branch(branchInfo(branch, repositories = listOf(repository))))
    val selection = BranchesTreeSelection(arrayOf(TreePath(node)))
    val usedProjects = mutableListOf<Project>()
    val treeAction = object : BranchesDashboardActions.BranchesActionBase() {
      override fun update(e: AnActionEvent, project: Project, branches: Collection<BranchInfo>, selection: BranchesTreeSelection) {
        usedProjects += project
      }

      override fun actionPerformed(e: AnActionEvent) = Unit
    }
    val refAction = object : GitSingleRefAction<GitReference>({ "" }) {
      override fun actionPerformed(e: AnActionEvent, project: Project, repositories: List<GitRepository>, reference: GitReference) {
        usedProjects += project
      }
    }
    fun event(action: AnAction, settingsProject: Project?): AnActionEvent {
      val context = DataContext { dataId ->
        when (dataId) {
          CommonDataKeys.PROJECT.name -> member
          GitGroupBranchDataKeys.SETTINGS_PROJECT.name -> settingsProject
          GIT_BRANCHES_TREE_SELECTION.name -> selection
          GitSingleRefActions.SELECTED_REF_DATA_KEY.name -> branch
          GitBranchActionsDataKeys.AFFECTED_REPOSITORIES.name -> listOf(repository)
          else -> null
        }
      }
      return AnActionEvent.createEvent(action, context, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
    }

    treeAction.update(event(treeAction, host))
    refAction.actionPerformed(event(refAction, host))
    assertThat(usedProjects).containsExactly(host, host)

    usedProjects.clear()
    treeAction.update(event(treeAction, null))
    refAction.actionPerformed(event(refAction, null))
    assertThat(usedProjects).describedAs("Without the key, the project of the event is used").containsExactly(member, member)
  }

  private object TestSelectionHandler : BranchesDashboardTreeSelectionHandler {
    override var selectionAction: BranchesDashboardTreeSelectionHandler.SelectionAction? = null
    override fun filterBy(branches: List<String>, repositories: Set<GitRepository>) = Unit
    override fun navigateTo(navigatable: VcsLogNavigatable, focus: Boolean) = Unit
  }

  private object TestTreeModel : BranchesTreeModelBase(), BranchesDashboardTreeModel {
    override var showOnlyMy: Boolean = false
    override val groupingConfig: Map<GroupingKey, Boolean> = emptyMap()
  }

  private fun checkToggle(actionId: String, read: (GitVcsSettings) -> Boolean): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val host = hostFixture.get()
    val member = memberFixture.get()
    val action = ActionManager.getInstance().getAction(actionId) as ToggleAction
    val hostValue = read(GitVcsSettings.getInstance(host))
    val memberValue = read(GitVcsSettings.getInstance(member))

    val event = createEvent(action, project = member, settingsProject = host)
    ActionUtil.performAction(action, event)

    assertThat(read(GitVcsSettings.getInstance(host))).describedAs("The tree reads the settings of the host").isEqualTo(!hostValue)
    assertThat(action.isSelected(event)).describedAs("The menu shows the state of the tree").isEqualTo(!hostValue)
    assertThat(read(GitVcsSettings.getInstance(member))).describedAs("The active member keeps its settings").isEqualTo(memberValue)

    ActionUtil.performAction(action, createEvent(action, project = member, settingsProject = null))
    assertThat(read(GitVcsSettings.getInstance(member))).describedAs("Without the key, the project of the event is used").isEqualTo(!memberValue)
  }

  private fun createEvent(action: ToggleAction, project: Project, settingsProject: Project?): AnActionEvent {
    val context = DataContext { dataId ->
      when (dataId) {
        CommonDataKeys.PROJECT.name -> project
        GitGroupBranchDataKeys.SETTINGS_PROJECT.name -> settingsProject
        else -> null
      }
    }
    return AnActionEvent.createEvent(action, context, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
  }
}
