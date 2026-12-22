// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import com.intellij.dvcs.DvcsUtil
import com.intellij.mock.MockVirtualFile
import com.intellij.openapi.project.Project
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import git4idea.GitLocalBranch
import git4idea.GitStandardRemoteBranch
import git4idea.GitTag
import git4idea.branch.GitBranchesTreeTestContext.Companion.NOT_ORIGIN
import git4idea.branch.GitBranchesTreeTestContext.Companion.ORIGIN
import git4idea.branch.GitBranchesTreeTestContext.Companion.branchInfo
import git4idea.branch.GitBranchesTreeTestContext.Companion.branchesTreeTest
import git4idea.branch.GitBranchesTreeTestContext.Companion.tagInfo
import git4idea.repo.GitRepository
import git4idea.test.MockGitRepository
import git4idea.ui.branch.dashboard.BranchNodeDescriptor
import git4idea.ui.branch.dashboard.BranchTreeNode
import git4idea.ui.branch.dashboard.BranchesDashboardFilteringLogic
import git4idea.ui.branch.dashboard.BranchesLogRootFilter
import git4idea.ui.branch.dashboard.BranchesProjectGroup
import git4idea.ui.branch.dashboard.BranchesProjectGroups
import git4idea.ui.branch.dashboard.BranchesProjectMember
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class GitBranchesTreeStructureTest {
  private val projectFixture = projectFixture()
  private val project: Project get() = projectFixture.get()
  private val memberFixture1 = projectFixture()
  private val memberFixture2 = projectFixture()

  private lateinit var repo1: GitRepository
  private lateinit var repo2: GitRepository

  @BeforeEach
  fun setUp() {
    repo1 = MockGitRepository(project, LightVirtualFile("repo-1"))
    repo2 = MockGitRepository(project, LightVirtualFile("repo-2"))
  }

  @Test
  fun `test remote and local nodes are missing if have no children`() = branchesTreeTest(project, groupByDirectories = false) {
    setState(localBranches = listOf("qqq"), remoteBranches = emptyList(), expanded = true)
    assertTree("""
      |-ROOT
      | HEAD
      | -LOCAL
      |  BRANCH:qqq
    """.trimMargin())

    setState(localBranches = emptyList(), remoteBranches = listOf("qqq"), expanded = true)
    assertTree("""
      |-ROOT
      | HEAD
      | -REMOTE
      |  BRANCH:origin/qqq
    """.trimMargin())
  }

  @Test
  fun `test remote grouped by origin`() = branchesTreeTest(project) {
    setRawState(
      localBranches = listOf(),
      remoteBranches = listOf(
        branchInfo(GitStandardRemoteBranch(NOT_ORIGIN, "a-branch")),
        branchInfo(GitStandardRemoteBranch(ORIGIN, "main")),
        branchInfo(GitStandardRemoteBranch(ORIGIN, "branch")),
        branchInfo(GitStandardRemoteBranch(NOT_ORIGIN, "group/branch")),
        branchInfo(GitStandardRemoteBranch(NOT_ORIGIN, "Group/branch-1")),
      ),
      expanded = true
    )

    assertTree("""
      |-ROOT
      | HEAD
      | -REMOTE
      |  -REMOTE:not-origin
      |   -GROUP:Group
      |    BRANCH:not-origin/Group/branch-1
      |   -GROUP:group
      |    BRANCH:not-origin/group/branch
      |   BRANCH:not-origin/a-branch
      |  -REMOTE:origin
      |   BRANCH:origin/branch
      |   BRANCH:origin/main
    """.trimMargin())
  }

  @Test
  fun `test group by directory tree structure with favorites`() = branchesTreeTest(project) {
    setRawState(
      localBranches = listOf(
        branchInfo(GitLocalBranch("aaaa")),
        branchInfo(GitLocalBranch("favorite"), isFavorite = true),
        branchInfo(GitLocalBranch("group/favorite"), isFavorite = true),
        branchInfo(GitLocalBranch("a-group/aaaa")),
      ),
      remoteBranches = listOf(
        branchInfo(GitStandardRemoteBranch(ORIGIN, "aa")),
        branchInfo(GitStandardRemoteBranch(ORIGIN, "favorite"), isFavorite = true),
        branchInfo(GitStandardRemoteBranch(ORIGIN, "group/favorite"), isFavorite = true),
        branchInfo(GitStandardRemoteBranch(ORIGIN, "a-group/aaaa")),
      ),
      tags = listOf(
        tagInfo(GitTag("group/tag"), isFavorite = true),
        tagInfo(GitTag("group/a-tag")),
      ),
      expanded = true,
    )

    assertTree("""
      |-ROOT
      | HEAD
      | -LOCAL
      |  BRANCH:favorite
      |  -GROUP:group
      |   BRANCH:group/favorite
      |  -GROUP:a-group
      |   BRANCH:a-group/aaaa
      |  BRANCH:aaaa
      | -REMOTE
      |  -REMOTE:origin
      |   BRANCH:origin/favorite
      |   -GROUP:group
      |    BRANCH:origin/group/favorite
      |   -GROUP:a-group
      |    BRANCH:origin/a-group/aaaa
      |   BRANCH:origin/aa
      | -TAG
      |  -GROUP:group
      |   TAG:group/tag
      |   TAG:group/a-tag
    """.trimMargin())
  }

  @Test
  fun `test simple group by repos`() = branchesTreeTest(project, groupByDirectories = false, groupByRepos = true) {
    setRawState(
      localBranches = listOf(
        branchInfo(GitLocalBranch("main"), repositories = listOf(repo1))
      ),
      remoteBranches = listOf(
        branchInfo(GitStandardRemoteBranch(NOT_ORIGIN, "a-branch"), repositories = listOf(repo1, repo2)),
        branchInfo(GitStandardRemoteBranch(ORIGIN, "a-branch"), repositories = listOf(repo2)),
      ),
      tags = listOf(
        tagInfo(GitTag("tag"), repositories = listOf(repo2)),
      ),
      expanded = true,
    )

    val repo1Name = DvcsUtil.getShortRepositoryName(repo1)
    val repo2Name = DvcsUtil.getShortRepositoryName(repo2)
    assertTree("""
      |-ROOT
      | HEAD
      | -LOCAL
      |  -REPO:$repo1Name
      |   BRANCH:main
      | -REMOTE
      |  -REPO:$repo1Name
      |   BRANCH:not-origin/a-branch
      |  -REPO:$repo2Name
      |   BRANCH:not-origin/a-branch
      |   BRANCH:origin/a-branch
      | -TAG
      |  -REPO:$repo2Name
      |   TAG:tag
    """.trimMargin())
  }

  @Test
  fun `test multiple repos without grouping`() = branchesTreeTest(project, groupByDirectories = false) {
    setRawState(
      localBranches = listOf(
        branchInfo(GitLocalBranch("main"), repositories = listOf(repo1))
      ),
      remoteBranches = listOf(
        branchInfo(GitStandardRemoteBranch(NOT_ORIGIN, "a-branch"), repositories = listOf(repo1, repo2)),
        branchInfo(GitStandardRemoteBranch(ORIGIN, "a-branch"), repositories = listOf(repo2)),
      ),
      tags = listOf(
        tagInfo(GitTag("tag"), repositories = listOf(repo1, repo2)),
      ),
      expanded = true,
    )

    assertTree("""
      |-ROOT
      | HEAD
      | -LOCAL
      |  BRANCH:main
      | -REMOTE
      |  BRANCH:not-origin/a-branch
      |  BRANCH:origin/a-branch
      | -TAG
      |  TAG:tag
    """.trimMargin())
  }

  @Test
  fun `test refs grouped by the projects of a workspace`() = branchesTreeTest(project, groupByDirectories = false) {
    projectGroups = listOf(
      BranchesProjectGroup("/a", "a", "~/a", listOf(repo1)),
      BranchesProjectGroup("/b", "b", "~/b", listOf(repo2)),
    )
    setRawState(
      localBranches = listOf(
        branchInfo(GitLocalBranch("main"), repositories = listOf(repo1, repo2)),
        branchInfo(GitLocalBranch("feature"), repositories = listOf(repo1)),
      ),
      remoteBranches = listOf(
        branchInfo(GitStandardRemoteBranch(ORIGIN, "main"), repositories = listOf(repo2)),
      ),
      expanded = true,
    )

    assertTree("""
      |-ROOT
      | -PROJECT:/a
      |  HEAD
      |  -LOCAL
      |   BRANCH:main
      |   BRANCH:feature
      | -PROJECT:/b
      |  HEAD
      |  -LOCAL
      |   BRANCH:main
      |  -REMOTE
      |   BRANCH:origin/main
    """.trimMargin())

    val projectRows = (tree.model.root as BranchTreeNode).children().toList().map { (it as BranchTreeNode).getNodeDescriptor() as BranchNodeDescriptor.Project }
    for ((projectRow, repository) in projectRows.zip(listOf(repo1, repo2))) {
      val head = projectRow.children.first() as BranchNodeDescriptor.Head
      assertEquals(listOf(repository), head.repositories, "The HEAD row of ${projectRow.group.name} stands for the repositories of the project")
      val main = projectRow.children.filterIsInstance<BranchNodeDescriptor.TopLevelGroup>().first().children
        .filterIsInstance<BranchNodeDescriptor.Branch>().single { it.branchInfo.branchName == "main" }
      assertEquals(listOf(repository), main.branchInfo.repositories, "A branch of ${projectRow.group.name} is in the repositories of the project only")
    }
  }

  @Test
  fun `test repositories go to the projects whose VCS mappings have their roots`() {
    val repo3 = MockGitRepository(project, LightVirtualFile("repo-3"))
    val members = listOf(
      BranchesProjectMember("/a", "a", "~/a", setOf(repo1.root, repo2.root)),
      BranchesProjectMember("/empty", "empty", "~/empty", emptySet()),
      BranchesProjectMember("/b", "b", "~/b", setOf(repo2.root)),
    )

    val groups = BranchesProjectGroups.group(members, listOf(repo1, repo2, repo3))

    assertEquals(listOf("/a", "/b", repo3.root.path), groups.map { it.id },
                 "A project with no repository gets no group, and a repository of no project gets a group of its own after the projects")
    assertEquals(listOf(repo1, repo2), groups[0].repositories)
    assertEquals(listOf(repo2), groups[1].repositories, "A repository that two projects map belongs to both")
    assertEquals(listOf(repo3), groups[2].repositories)
    assertEquals(null, groups[2].location)
  }

  @Test
  fun `test each project groups refs by repos`() = branchesTreeTest(project, groupByDirectories = false, groupByRepos = true) {
    projectGroups = listOf(
      BranchesProjectGroup("/a", "a", "~/a", listOf(repo1, repo2)),
      BranchesProjectGroup("/b", "b", "~/b", listOf(repo2)),
    )
    setRawState(
      localBranches = listOf(
        branchInfo(GitLocalBranch("main"), repositories = listOf(repo1, repo2)),
      ),
      remoteBranches = emptyList(),
      expanded = true,
    )

    val repo1Name = DvcsUtil.getShortRepositoryName(repo1)
    val repo2Name = DvcsUtil.getShortRepositoryName(repo2)
    assertTree("""
      |-ROOT
      | -PROJECT:/a
      |  HEAD
      |  -LOCAL
      |   -REPO:$repo1Name
      |    BRANCH:main
      |   -REPO:$repo2Name
      |    BRANCH:main
      | -PROJECT:/b
      |  HEAD
      |  -LOCAL
      |   -REPO:$repo2Name
      |    BRANCH:main
    """.trimMargin())
  }

  @Test
  fun `test directories and tags are grouped inside each project`() = branchesTreeTest(project, groupByDirectories = true) {
    projectGroups = listOf(
      BranchesProjectGroup("/a", "a", "~/a", listOf(repo1)),
      BranchesProjectGroup("/b", "b", "~/b", listOf(repo2)),
    )
    setRawState(
      localBranches = listOf(branchInfo(GitLocalBranch("dir/main"), repositories = listOf(repo1, repo2))),
      remoteBranches = emptyList(),
      tags = listOf(tagInfo(GitTag("v/1"), repositories = listOf(repo2))),
      expanded = true,
    )

    assertTree("""
      |-ROOT
      | -PROJECT:/a
      |  HEAD
      |  -LOCAL
      |   -GROUP:dir
      |    BRANCH:dir/main
      | -PROJECT:/b
      |  HEAD
      |  -LOCAL
      |   -GROUP:dir
      |    BRANCH:dir/main
      |  -TAG
      |   -GROUP:v
      |    TAG:v/1
    """.trimMargin())
  }

  @Test
  fun `test only the host of a workspace of several projects groups refs by project`() {
    val member1 = memberFixture1.get()
    val member2 = memberFixture2.get()

    assertEquals(listOf(member1, member2), BranchesProjectGroups.membersOfHost(project, listOf(member1, member2)),
                 "The host is not in the projects of its workspace")
    assertEquals(null, BranchesProjectGroups.membersOfHost(member1, listOf(member1, member2, project)),
                 "A member of a workspace of three projects shows the refs of its own roots together")
    assertEquals(null, BranchesProjectGroups.membersOfHost(project, listOf(project)),
                 "A standalone project of several roots shows the refs of its roots together")
    assertEquals(null, BranchesProjectGroups.membersOfHost(project, listOf(member1)),
                 "A workspace of one project shows no project rows")
  }

  @Test
  fun `test a submodule that no project maps goes to the project of its parent repository`() {
    val submoduleRoot = MockVirtualFile.dir("sub")
    val parentRoot = MockVirtualFile.dir("parent", submoduleRoot)
    val otherRoot = MockVirtualFile.dir("other")
    MockVirtualFile.dir("ws", parentRoot, otherRoot)
    val parent = MockGitRepository(project, parentRoot)
    val submodule = MockGitRepository(project, submoduleRoot)
    val other = MockGitRepository(project, otherRoot)
    val members = listOf(
      BranchesProjectMember("/a", "a", "~/a", setOf(parentRoot), basePath = parentRoot.path),
      BranchesProjectMember("/b", "b", "~/b", setOf(otherRoot), basePath = otherRoot.path),
    )

    val groups = BranchesProjectGroups.group(members, listOf(parent, submodule, other))

    assertEquals(listOf("/a", "/b"), groups.map { it.id }, "A submodule gets no row of its own")
    assertEquals(listOf(parent, submodule), groups[0].repositories)
    assertEquals(listOf(other), groups[1].repositories)
  }

  @Test
  fun `test a repository that no project maps goes to the closest project folder around it`() {
    val nestedRoot = MockVirtualFile.dir("nested")
    val innerDir = MockVirtualFile.dir("inner", nestedRoot)
    val mappedRoot = MockVirtualFile.dir("mapped")
    val outerDir = MockVirtualFile.dir("outer", innerDir, mappedRoot)
    val strayRoot = MockVirtualFile.dir("stray")
    MockVirtualFile.dir("ws", outerDir, strayRoot)
    val mapped = MockGitRepository(project, mappedRoot)
    val nested = MockGitRepository(project, nestedRoot)
    val stray = MockGitRepository(project, strayRoot)
    val members = listOf(
      // A folder of two repositories that maps one of them.
      BranchesProjectMember("/outer", "outer", "~/outer", setOf(mappedRoot), basePath = outerDir.path),
      BranchesProjectMember("/inner", "inner", "~/inner", emptySet(), basePath = innerDir.path),
    )

    val groups = BranchesProjectGroups.group(members, listOf(mapped, nested, stray))

    assertEquals(listOf("/outer", "/inner", strayRoot.path), groups.map { it.id })
    assertEquals(listOf(mapped), groups[0].repositories)
    assertEquals(listOf(nested), groups[1].repositories, "The closest project folder around the repository owns it")
    assertEquals(listOf(stray), groups[2].repositories, "A repository out of each project folder gets a group of its own")
  }

  @Test
  fun `test project rows expanded at the start follow the workspace`() {
    val a = BranchesProjectGroup("/ws/a", "a", "~/ws/a", listOf(repo1))
    val b = BranchesProjectGroup("/ws/b", "b", "~/ws/b", listOf(repo2))

    assertEquals(setOf("/ws/a"), BranchesProjectGroups.initiallyExpanded(listOf(a), emptySet()),
                 "The row of the one project is expanded, also while the Workspace tree collapses it")
    assertEquals(setOf("/ws/b"), BranchesProjectGroups.initiallyExpanded(listOf(a, b), setOf("/ws/b", "/ws/other")),
                 "Only the rows of the projects that the Workspace tree expands are expanded")
    assertEquals(emptySet<String>(), BranchesProjectGroups.initiallyExpanded(listOf(a, b), emptySet()))
    assertEquals(null, BranchesProjectGroups.initiallyExpanded(listOf(a, b), null),
                 "Without the Workspace tree, the rows keep their state")
  }

  @Test
  fun `test project rows take the expanded rows of the workspace`() = branchesTreeTest(project, groupByDirectories = false) {
    showTwoProjects()

    BranchesProjectGroups.expandProjectRows(tree, setOf("/b"))

    assertTree("""
      |-ROOT
      | +PROJECT:/a
      | -PROJECT:/b
      |  HEAD
      |  -LOCAL
      |   BRANCH:other
    """.trimMargin())
  }

  @Test
  fun `test project rows keep their state while the workspace shows no project`() = branchesTreeTest(project, groupByDirectories = false) {
    showTwoProjects()
    BranchesProjectGroups.expandProjectRows(tree, setOf("/b"))
    val before = printTree()

    BranchesProjectGroups.expandProjectRows(tree, null)

    assertTree(before)
  }

  @Test
  fun `test a project row that holds the selection stays expanded`() = branchesTreeTest(project, groupByDirectories = false) {
    showTwoProjects()
    selectBranch("main")

    BranchesProjectGroups.expandProjectRows(tree, emptySet())

    assertTree("""
      |-ROOT
      | -PROJECT:/a
      |  HEAD
      |  -LOCAL
      |   [BRANCH:main]
      | +PROJECT:/b
    """.trimMargin())
  }

  private fun GitBranchesTreeTestContext.showTwoProjects() {
    projectGroups = listOf(
      BranchesProjectGroup("/a", "a", "~/a", listOf(repo1)),
      BranchesProjectGroup("/b", "b", "~/b", listOf(repo2)),
    )
    setRawState(
      localBranches = listOf(
        branchInfo(GitLocalBranch("main"), repositories = listOf(repo1)),
        branchInfo(GitLocalBranch("other"), repositories = listOf(repo2)),
      ),
      remoteBranches = emptyList(),
      expanded = true,
    )
  }

  @Test
  fun `test root filter of the log for a selection of the tree`() {
    val logRoots = listOf(repo1.root, repo2.root)
    val byName = filteringLogic(filterByBranchAndRoot = false, dropRootFilter = true)
    val legacyWorkspace = filteringLogic(filterByBranchAndRoot = true, dropRootFilter = false)
    val projectRows = filteringLogic(filterByBranchAndRoot = true, dropRootFilter = true)

    assertEquals(BranchesLogRootFilter.Keep, BranchesLogRootFilter.of(byName, listOf(repo1), logRoots))
    assertEquals(BranchesLogRootFilter.Keep, BranchesLogRootFilter.of(legacyWorkspace, emptyList(), logRoots),
                 "A selection with no repositories keeps the root filter that the user set")
    assertEquals(BranchesLogRootFilter.Set(null), BranchesLogRootFilter.of(projectRows, emptyList(), logRoots),
                 "Refs of several projects drop the root filter of one project")
    assertEquals(BranchesLogRootFilter.Set(listOf(repo1.root)), BranchesLogRootFilter.of(legacyWorkspace, listOf(repo1), logRoots))
    assertEquals(BranchesLogRootFilter.Set(null), BranchesLogRootFilter.of(projectRows, listOf(repo2, repo1), logRoots),
                 "A filter by each root of the log is no filter")
  }

  private fun filteringLogic(filterByBranchAndRoot: Boolean, dropRootFilter: Boolean) = object : BranchesDashboardFilteringLogic {
    override fun showBranchesMatchingRootFilter(): Boolean = !filterByBranchAndRoot
    override fun filterByBranchAndRoot(): Boolean = filterByBranchAndRoot
    override fun dropRootFilterWithoutRepositories(): Boolean = dropRootFilter
  }
}
