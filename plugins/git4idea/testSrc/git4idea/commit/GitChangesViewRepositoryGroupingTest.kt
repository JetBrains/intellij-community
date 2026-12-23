// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.commit

import com.intellij.openapi.vcs.changes.ChangesViewUtil
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserChangeListNode
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode
import com.intellij.openapi.vcs.changes.ui.ChangesGroupingSupport
import com.intellij.openapi.vcs.changes.ui.ChangesGroupingSupport.Companion.REPOSITORY_GROUPING
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.refresh
import com.intellij.vcs.test.updateChangeListManager
import git4idea.repo.GitRepository
import git4idea.test.GitSingleRepoContext
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import git4idea.test.registerRepo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The grouping by repository in the Changes view. */
@TestApplication
internal class GitChangesViewRepositoryGroupingTest {
  private val fixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = fixture.get()

  @Test
  fun `linked worktrees of one repository are separate groups`(): Unit = with(context) {
    val worktree = addWorktree("feature")
    createStagedFile(repo, "a.txt")
    createStagedFile(worktree, "b.txt")

    assertThat(getChangeListChildren()).containsExactlyInAnyOrder(repo.root.name, worktree.root.name)
  }

  @Test
  fun `one repository is not a group`(): Unit = with(context) {
    createStagedFile(repo, "a.txt")

    assertThat(getChangeListChildren()).containsExactly("a.txt")
  }

  private fun GitSingleRepoContext.addWorktree(name: String): GitRepository {
    val path = testNioRoot.resolve(name)
    git("worktree add -b $name $path")
    refresh()
    return registerRepo(project, path)
  }

  private fun GitSingleRepoContext.createStagedFile(repository: GitRepository, path: String) {
    cd(repository.root.path)
    touch(path, "content")
    repository.git("add $path")
  }

  /** The names of the nodes directly under the only changelist. */
  private fun GitSingleRepoContext.getChangeListChildren(): List<String> {
    refresh()
    updateChangeListManager()

    val grouping = checkNotNull(ChangesGroupingSupport.findFactory(REPOSITORY_GROUPING))
    val model = ChangesViewUtil.createTreeModel(project, grouping, changeListManager.changeLists, emptyList(), emptyList()) { true }
    val changeListNode = (model.root as ChangesBrowserNode<*>).iterateNodeChildren().single() as ChangesBrowserChangeListNode
    return changeListNode.iterateNodeChildren().map { it.textPresentation }.toList()
  }
}
