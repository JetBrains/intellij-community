// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.workingTrees

import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.git.actions.GitSingleRefActions
import git4idea.GitLocalBranch
import git4idea.GitReference
import git4idea.actions.branch.GitBranchActionsDataKeys
import git4idea.i18n.GitBundle
import git4idea.repo.GitRepository
import git4idea.test.GitSingleRepoContext
import git4idea.test.createSubRepository
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import git4idea.ui.branch.GitBranchActionWrapper
import git4idea.workingTrees.actions.GitCreateWorkingTreeAction
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKey("git.enable.working.trees.feature", "true")
internal class GitCreateWorkingTreeActionTest {
  private val contextFixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = contextFixture.get()

  @Test
  @RegistryKey("git.enable.working.trees.feature", "false")
  fun `test action is hidden when the feature is off`(): Unit = with(context) {
    val event = actionEvent(ref = null)
    GitCreateWorkingTreeAction().update(event)
    assertThat(event.presentation.isVisible).describedAs("The action must be hidden when the feature is unsupported").isFalse()
    assertThat(event.presentation.isEnabled).isFalse()
  }

  @Test
  fun `test action shows the generic text without a context ref`(): Unit = with(context) {
    val event = actionEvent(ref = null)
    GitCreateWorkingTreeAction().update(event)
    assertThat(event.presentation.isEnabledAndVisible).isTrue()
    assertThat(event.presentation.text).isEqualTo(GitBundle.message("action.Git.CreateNewWorkingTree.text"))
    assertThat(event.presentation.getClientProperty(ActionUtil.SECONDARY_ICON)).isNull()
  }

  @Test
  fun `test action shows the from-branch text for a branch context ref`(): Unit = with(context) {
    val branch = repo.currentBranch!!
    val event = actionEvent(ref = branch)
    GitCreateWorkingTreeAction().update(event)
    assertThat(event.presentation.isEnabledAndVisible).isTrue()
    assertThat(event.presentation.text).isEqualTo(GitBundle.message("action.Git.CreateNewWorkingTree.from.branch.text", branch.name))
    assertThat(event.presentation.getClientProperty(ActionUtil.SECONDARY_ICON)).isNull()
  }

  @Test
  fun `test action gets the branch of the branch submenu wrapper`(): Unit = with(context) {
    val branch = GitLocalBranch("feature")
    val wrapped = GitBranchActionWrapper.wrapActions(arrayOf(GitCreateWorkingTreeAction()), null, branch, repo, listOf(repo)).single()
    // the wrapper adds its snapshot only to a context of the platform kind, not to a plain lambda context
    val ctx = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink -> sink[CommonDataKeys.PROJECT] = project }
    val event = AnActionEvent.createEvent(wrapped, ctx, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
    wrapped.update(event)
    assertThat(event.presentation.isEnabledAndVisible).isTrue()
    assertThat(event.presentation.text)
      .describedAs("The branch submenu of the Git Log must pass its branch to the action")
      .isEqualTo(GitBundle.message("action.Git.CreateNewWorkingTree.from.branch.text", branch.name))
  }

  @Test
  fun `test HEAD of several repositories gets their common current branch`(): Unit = with(context) {
    val first = repo.createSubRepository("first")
    val second = repo.createSubRepository("second", addToGitIgnore = false)
    val event = currentBranchEvent(listOf(first, second))
    GitCreateWorkingTreeAction().update(event)
    assertThat(event.presentation.isEnabledAndVisible).isTrue()
    assertThat(event.presentation.text)
      .describedAs("HEAD of a project row of the branches tree stands for the current branch of the repositories of its project")
      .isEqualTo(GitBundle.message("action.Git.CreateNewWorkingTree.from.branch.text", first.currentBranch!!.name))
  }

  @Test
  fun `test HEAD of several repositories on different branches gets no branch`(): Unit = with(context) {
    val first = repo.createSubRepository("first")
    val second = repo.createSubRepository("second", addToGitIgnore = false)
    second.git("checkout -b other")
    second.update()
    val event = currentBranchEvent(listOf(first, second))
    GitCreateWorkingTreeAction().update(event)
    assertThat(event.presentation.isEnabledAndVisible).isTrue()
    assertThat(event.presentation.text).isEqualTo(GitBundle.message("action.Git.CreateNewWorkingTree.text"))
  }
}

/** The context of HEAD of a project row of the branches tree, see `BranchesDashboardTreeController`. */
private fun GitSingleRepoContext.currentBranchEvent(repositories: List<GitRepository>): AnActionEvent {
  val ctx = DataContext { dataId ->
    when (dataId) {
      CommonDataKeys.PROJECT.name -> project
      GitBranchActionsDataKeys.USE_CURRENT_BRANCH.name -> true
      GitBranchActionsDataKeys.AFFECTED_REPOSITORIES.name -> repositories
      else -> null
    }
  }
  return AnActionEvent.createEvent(GitCreateWorkingTreeAction(), ctx, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
}

// A fresh repository with no commits needs a dedicated fixture (`makeInitialCommit = false`), so it lives in a
// separate test class. Two single-repo fixtures in one class initialize concurrently and race on the shared
// `Executor` current directory, which can fail an unrelated fixture's own `git commit`.
@TestApplication
@RegistryKey("git.enable.working.trees.feature", "true")
internal class GitCreateWorkingTreeActionFreshRepoTest {
  private val freshContextFixture = gitSingleRepoContextFixture(makeInitialCommit = false)
  private val freshContext: GitSingleRepoContext get() = freshContextFixture.get()

  @Test
  fun `test action is disabled in a repository with no commits`(): Unit = with(freshContext) {
    val event = actionEvent(ref = null)
    GitCreateWorkingTreeAction().update(event)
    assertThat(event.presentation.isVisible).isTrue()
    assertThat(event.presentation.isEnabled).describedAs("The action must be disabled in a fresh repository").isFalse()
    assertThat(event.presentation.description)
      .isEqualTo(GitBundle.message("action.Git.CreateNewWorkingTree.disabled.fresh.description"))
  }
}

private fun GitSingleRepoContext.actionEvent(ref: GitReference?): AnActionEvent {
  val ctx = DataContext { dataId ->
    when (dataId) {
      CommonDataKeys.PROJECT.name -> project
      GitSingleRefActions.SELECTED_REF_DATA_KEY.name -> ref
      else -> null
    }
  }
  return AnActionEvent.createEvent(GitCreateWorkingTreeAction(), ctx, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
}
