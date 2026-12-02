// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.log

import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.log.VcsLogProvider
import com.intellij.vcs.log.impl.VcsLogManager
import com.intellij.vcs.test.refresh
import git4idea.repo.GitRepository
import git4idea.test.GitPlatformTestContext
import git4idea.test.cloneRepo
import git4idea.test.createRepository
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import git4idea.test.initRepo
import git4idea.test.registerRepo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * The VCS Log must show the linked worktrees of one repository as a single log root.
 * The merge happens in [GitLogProvider.mergeAliasedRoots], applied by [VcsLogManager.findLogProviders].
 * The directory mappings keep every worktree root.
 */
@TestApplication
internal class GitLogProviderWorktreeMergeTest {
  private val contextFixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = contextFixture.get()

  @Test
  fun `test a linked worktree merges into the main checkout`(): Unit = with(context) {
    val main = createRepository(project, projectNioRoot, true)
    val worktreeRepo = addWorktree(main.root.path, testNioRoot.resolve("main-feature").toString())

    val logRoots = findLogRoots()
    assertThat(logRoots.map { it.path })
      .describedAs("The log must keep only the main checkout")
      .containsExactly(main.root.path)
    assertThat(logRoots.map { it.path }).doesNotContain(worktreeRepo.root.path)
  }

  @Test
  @RegistryKey("git.vcs.log.merge.linked.worktrees", "false")
  fun `test the registry key turns the merge off`(): Unit = with(context) {
    val main = createRepository(project, projectNioRoot, true)
    val worktreeRepo = addWorktree(main.root.path, testNioRoot.resolve("main-feature").toString())

    assertThat(findLogRoots().map { it.path })
      .describedAs("With the key off, the log must keep both roots")
      .containsExactlyInAnyOrder(main.root.path, worktreeRepo.root.path)
  }

  @Test
  fun `test independent repositories stay separate log roots`(): Unit = with(context) {
    val main = createRepository(project, projectNioRoot, true)
    val other = createRepository(project, projectNioRoot.resolve("other"), true)
    addWorktree(main.root.path, testNioRoot.resolve("main-feature").toString())

    assertThat(findLogRoots().map { it.path })
      .describedAs("An independent repository must keep its own log root")
      .containsExactlyInAnyOrder(main.root.path, other.root.path)
  }

  @Test
  fun `test the worktrees of a bare repository merge into one stable root`(): Unit = with(context) {
    val source = testNioRoot.resolve("source")
    initRepo(project, source, true)
    val bareRoot = testNioRoot.resolve("bare-repo")
    cloneRepo(project, source.toString(), bareRoot.resolve(".git").toString(), true)

    cd(bareRoot.resolve(".git"))
    git("worktree add ${bareRoot.resolve("wt-main")} -b wt-main")
    git("worktree add ${bareRoot.resolve("wt-feature")} -b feature")
    refresh()
    val wtMain = registerRepo(project, bareRoot.resolve("wt-main"))
    val wtFeature = registerRepo(project, bareRoot.resolve("wt-feature"))

    val expected = listOf(wtMain.root, wtFeature.root).minBy { it.path }
    assertThat(findLogRoots().map { it.path })
      .describedAs("Without a main checkout, the first root by path survives")
      .containsExactly(expected.path)
  }

  @Test
  fun `test a single linked worktree root is kept`(): Unit = with(context) {
    val main = createRepository(project, projectNioRoot, true)
    val worktreeRepo = addWorktree(main.root.path, testNioRoot.resolve("main-feature").toString())

    val provider = findLogProviders().getValue(main.root)
    assertThat(provider.mergeAliasedRoots(project, listOf(worktreeRepo.root)))
      .describedAs("A lone worktree root must survive the merge")
      .containsExactly(worktreeRepo.root)
  }

  private fun GitPlatformTestContext.addWorktree(mainRootPath: String, worktreePath: String): GitRepository {
    cd(mainRootPath)
    git("worktree add -B feature $worktreePath")
    refresh()
    return registerRepo(project, Path.of(worktreePath))
  }

  private fun GitPlatformTestContext.findLogProviders(): Map<VirtualFile, VcsLogProvider> {
    val roots = ProjectLevelVcsManager.getInstance(project).allVcsRoots.toList()
    return VcsLogManager.findLogProviders(roots, project)
  }

  private fun GitPlatformTestContext.findLogRoots(): Set<VirtualFile> = findLogProviders().keys
}
