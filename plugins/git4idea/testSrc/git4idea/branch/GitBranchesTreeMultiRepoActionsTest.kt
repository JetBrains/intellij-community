// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import com.intellij.dvcs.branch.GroupingKey
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.ui.Messages
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import git4idea.GitDisposable
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryTagsHolderImpl
import git4idea.test.GitPlatformTestContext
import git4idea.test.createRepository
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import git4idea.test.prepareRemoteRepo
import git4idea.ui.branch.dashboard.BranchNodeDescriptor
import git4idea.ui.branch.dashboard.BranchTreeNode
import git4idea.ui.branch.dashboard.BranchesDashboardActions
import git4idea.ui.branch.dashboard.BranchesDashboardUtil
import git4idea.ui.branch.dashboard.BranchesTreeSelection
import git4idea.ui.branch.dashboard.GIT_BRANCHES_TREE_SELECTION
import git4idea.ui.branch.dashboard.NodeDescriptorsModel
import git4idea.ui.branch.dashboard.RefsCollection
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.tree.TreePath
import kotlin.time.Duration.Companion.seconds

/** Runs the actions of the Branches panel on rows of two repositories. The panel groups the refs by repository. */
@TestApplication
internal class GitBranchesTreeMultiRepoActionsTest {
  private val contextFixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = contextFixture.get()

  private lateinit var first: GitRepository
  private lateinit var second: GitRepository
  private val repositories: List<GitRepository> get() = listOf(first, second)

  @BeforeEach
  fun setUp(): Unit = with(context) {
    first = createRepositoryWithRemote("first")
    second = createRepositoryWithRemote("second")
    dialogManager.onMessage { Messages.YES }
  }

  @Test
  fun `remote branches are deleted only in their selected repositories`() {
    first.git("push origin master:refs/heads/release")
    second.git("push origin master:refs/heads/release master:refs/heads/old")

    perform(BranchesDashboardActions.DeleteBranchAction(), first to "origin/release", second to "origin/old")

    assertThat(first.remoteBranches()).containsExactly("master")
    assertThat(second.remoteBranches()).containsExactly("master", "release")
  }

  @Test
  fun `a remote branch is deleted in each selected repository`() {
    repositories.forEach { it.git("push origin master:refs/heads/release") }

    perform(BranchesDashboardActions.DeleteBranchAction(), first to "origin/release", second to "origin/release")

    assertThat(first.remoteBranches()).containsExactly("master")
    assertThat(second.remoteBranches()).containsExactly("master")
  }

  @Test
  fun `a local branch is deleted in each selected repository`() {
    repositories.forEach { it.git("branch feature") }

    perform(BranchesDashboardActions.DeleteBranchAction(), first to "feature", second to "feature")

    assertThat(first.gitLines("for-each-ref refs/heads/feature")).isEmpty()
    assertThat(second.gitLines("for-each-ref refs/heads/feature")).isEmpty()
  }

  @Test
  fun `a tag is deleted in each selected repository`() {
    repositories.forEach { it.git("tag v1") }

    perform(BranchesDashboardActions.DeleteBranchAction(), first to "v1", second to "v1")

    assertThat(first.gitLines("tag -l")).isEmpty()
    assertThat(second.gitLines("tag -l")).isEmpty()
  }

  @Test
  fun `local branches are updated only in their selected repositories`() {
    repositories.forEach { it.publishNewerCommit("feature-a", "feature-b") }

    perform(BranchesDashboardActions.UpdateSelectedBranchAction(), first to "feature-a", second to "feature-b")

    assertThat(first.branchesWithNewerCommit()).containsExactly("feature-a")
    assertThat(second.branchesWithNewerCommit()).containsExactly("feature-b")
  }

  @Test
  fun `a local branch is updated in each selected repository`() {
    repositories.forEach { it.publishNewerCommit("feature") }

    perform(BranchesDashboardActions.UpdateSelectedBranchAction(), first to "feature", second to "feature")

    assertThat(first.branchesWithNewerCommit()).containsExactly("feature")
    assertThat(second.branchesWithNewerCommit()).containsExactly("feature")
  }

  @Test
  fun `update is disabled when the selected branches have no upstream in their repositories`() {
    first.git("branch feature-a")
    first.git("push origin master:refs/heads/feature-b")
    first.git("branch --track feature-b origin/feature-b")
    second.git("branch feature-b")

    val event = createEvent(first to "feature-a", second to "feature-b")
    BranchesDashboardActions.UpdateSelectedBranchAction().update(event)

    assertThat(event.presentation.isEnabled).isFalse()
  }

  @Test
  fun `selection has the repositories of all rows of a branch`() {
    repositories.forEach { it.git("branch feature") }

    val selection = select(first to "feature", second to "feature")

    assertThat(selection.repositoriesOfSelectedBranches).containsExactly(first, second)
    assertThat(selection.getSelectedRepositories(selection.selectedBranches.first())).containsExactly(first, second)
  }

  /** Runs [action] on the rows of the refs and waits for the coroutines that it starts. */
  private fun perform(action: AnAction, vararg refs: Pair<GitRepository, String>) {
    val event = createEvent(*refs)
    action.update(event)
    assertThat(event.presentation.isEnabled).isTrue()

    val scopeJob = GitDisposable.getInstance(context.project).coroutineScope.coroutineContext.job
    val runningJobs = scopeJob.children.toSet()
    action.actionPerformed(event)
    timeoutRunBlocking(30.seconds) { (scopeJob.children.toSet() - runningJobs).joinAll() }
  }

  private fun createEvent(vararg refs: Pair<GitRepository, String>): AnActionEvent {
    val selection = select(*refs)
    return TestActionEvent.createTestEvent(CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink ->
      sink[CommonDataKeys.PROJECT] = context.project
      sink[GIT_BRANCHES_TREE_SELECTION] = selection
    })
  }

  private fun select(vararg refs: Pair<GitRepository, String>): BranchesTreeSelection {
    val nodes = buildTree().depthFirstEnumeration().asSequence().filterIsInstance<BranchTreeNode>().toList()
    val paths = refs.map { (repository, refName) ->
      val refNode = nodes.single { node ->
        (node.getNodeDescriptor() as? BranchNodeDescriptor.Ref)?.refInfo?.refName == refName &&
        (node.parent?.getNodeDescriptor() as? BranchNodeDescriptor.Repository)?.repository == repository
      }
      TreePath(refNode.path)
    }
    return BranchesTreeSelection(paths.toTypedArray())
  }

  private fun buildTree(): BranchTreeNode {
    repositories.forEach {
      it.update()
      (it.tagsHolder as GitRepositoryTagsHolderImpl).updateForTests()
    }
    val project = context.project
    val refs = RefsCollection(BranchesDashboardUtil.getLocalBranches(project, repositories).toMutableSet(),
                              BranchesDashboardUtil.getRemoteBranches(project, repositories).toMutableSet(),
                              BranchesDashboardUtil.getTags(project, repositories).toMutableSet())
    val groupingConfig = mapOf(GroupingKey.GROUPING_BY_REPOSITORY to true, GroupingKey.GROUPING_BY_DIRECTORY to false)
    val root = BranchTreeNode(BranchNodeDescriptor.Root())
    NodeDescriptorsModel.buildTreeNodes(project, refs, { true }, groupingConfig).forEach { root.addWithChildren(it) }
    return root
  }

  private fun BranchTreeNode.addWithChildren(descriptor: BranchNodeDescriptor) {
    val node = BranchTreeNode(descriptor)
    add(node)
    descriptor.children.forEach { node.addWithChildren(it) }
  }

  private fun GitPlatformTestContext.createRepositoryWithRemote(name: String): GitRepository {
    val repository = createRepository(project, testNioRoot.resolve(name).toString())
    prepareRemoteRepo(repository, testNioRoot.resolve("$name-parent.git"))
    return repository
  }

  /** Creates the branches with upstreams, and then moves the upstreams to a commit that the branches do not have. */
  private fun GitRepository.publishNewerCommit(vararg branches: String) {
    branches.forEach { git("push origin master:refs/heads/$it") }
    branches.forEach { git("branch --track $it origin/$it") }
    git("commit --allow-empty -m newer")
    branches.forEach { git("push origin master:refs/heads/$it") }
  }

  private fun GitRepository.branchesWithNewerCommit(): List<String> =
    gitLines("for-each-ref --contains master --format='%(refname:short)' refs/heads/feature*")

  private fun GitRepository.remoteBranches(): List<String> =
    gitLines("ls-remote --heads origin").map { it.substringAfter("refs/heads/") }

  private fun GitRepository.gitLines(command: String): List<String> = git(command).lines().filter { it.isNotEmpty() }
}
