// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.dvcs.DvcsUtil
import com.intellij.dvcs.repo.Repository
import com.intellij.dvcs.repo.repositoryId
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.ui.Messages
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.git.repo.GitRepositoriesHolder
import git4idea.actions.GitAbortOperationAction
import git4idea.branch.GitBranchUtil
import git4idea.test.GitSingleRepoContext
import git4idea.test.file
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import git4idea.test.last
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Checks the UI for a cherry-pick or a revert that stops at a conflict on a detached HEAD. */
@TestApplication
internal class GitDetachedHeadOperationTest {
  private val contextFixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = contextFixture.get()

  @Test
  fun `cherry-pick can be aborted`(): Unit = with(context) {
    stopAtConflict("cherry-pick")
    checkAbort(GitAbortOperationAction.CherryPick())
  }

  @Test
  fun `revert can be aborted`(): Unit = with(context) {
    stopAtConflict("revert")
    checkAbort(GitAbortOperationAction.Revert())
  }

  @Test
  fun `cherry-pick is shown with the current revision`(): Unit = with(context) {
    stopAtConflict("cherry-pick")
    checkDisplayableText("Cherry-picking in")
  }

  @Test
  fun `revert is shown with the current revision`(): Unit = with(context) {
    stopAtConflict("revert")
    checkDisplayableText("Reverting in")
  }

  private fun GitSingleRepoContext.stopAtConflict(command: String) {
    val file = file("c.txt")
    file.create("initial\n").addCommit("initial")
    val commit = file.write("first\n").addCommit("first").hash()
    file.write("second\n").addCommit("second")
    git("checkout --detach")
    git("$command $commit", true)
    repo.update()
  }

  private fun GitSingleRepoContext.checkAbort(action: AnAction) {
    val event = TestActionEvent.createTestEvent(CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink ->
      sink[CommonDataKeys.PROJECT] = project
    })
    action.update(event)
    assertThat(event.presentation.isEnabledAndVisible).isTrue()

    dialogManager.onMessage { Messages.OK }
    action.actionPerformed(event)

    assertThat(repo.state).isEqualTo(Repository.State.DETACHED)
    assertThat(git("status --porcelain")).isEmpty()
  }

  private fun GitSingleRepoContext.checkDisplayableText(operation: String) {
    val revision = last()
    assertThat(GitBranchUtil.getDisplayableBranchText(repo)).isEqualTo("$operation ${DvcsUtil.getShortHash(revision)}")

    val repositoryInPopup = checkNotNull(GitRepositoriesHolder.getAndInit(project).get(repo.repositoryId()))
    assertThat(repositoryInPopup.state.getDisplayableBranchText()).isEqualTo("$operation $revision")
  }
}
