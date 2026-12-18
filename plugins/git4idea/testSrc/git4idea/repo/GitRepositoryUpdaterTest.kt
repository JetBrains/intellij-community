// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.updateChangeListManager
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl
import git4idea.status.GitRefreshListener
import git4idea.test.GitPlatformTestContext
import git4idea.test.assertChanges
import git4idea.test.assertNoChanges
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import git4idea.test.registerRepo
import git4idea.test.tac
import git4idea.workingTrees.ensureWorkingTreesUpToDateForTests
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

/**
 * Checks how [GitRepositoryUpdater] handles the changes that a Git command outside the IDE makes in the `.git` directory.
 */
@TestApplication
class GitRepositoryUpdaterTest {
  private val contextFixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = contextFixture.get()

  @Test
  fun `a change to gitignore refreshes only its worktree`(): Unit = with(context) {
    val main = initRepositoryWithRefFormat(usingReftable = false)
    tac(".gitignore")
    val linked = (1..4).map { index ->
      val name = "wt-$index"
      git("worktree add --detach $name")
      projectNioRoot.resolve(name)
    }.map { path ->
      registerRepo(project, path)
    }
    val repositories = linked + main
    val probe = "a.generated-temp-file"
    for (repo in repositories) repo.root.toNioPath().resolve(probe).writeText("test")
    processChangesOutsideIde()
    fun isUntracked(repo: GitRepository): Boolean =
      repo.untrackedFilesHolder.retrieveUntrackedFilePaths().any { it.path == "${repo.root.path}/$probe" }
    val updates = repositories.associateWith { AtomicInteger() }
    fun awaitUpdates() {
      changeListManager.waitUntilRefreshed()
      timeoutRunBlocking {
        for (repo in repositories) repo.untrackedFilesHolder.awaitNotBusy()
      }
    }
    for (repo in repositories) repo.untrackedFilesHolder.invalidate()
    awaitUpdates()
    assertThat(repositories.filter(::isUntracked)).containsExactlyElementsOf(repositories)
    val connection = project.messageBus.connect()
    try {
      connection.subscribe(GitRefreshListener.TOPIC, object : GitRefreshListener {
        override fun repositoryUpdated(repository: GitRepository) {
          updates[repository]?.incrementAndGet()
        }
      })
      for ((index, target) in repositories.withIndex()) {
        updates.values.forEach { it.set(0) }
        val ignore = checkNotNull(target.root.findChild(".gitignore"))
        ignore.toNioPath().writeText("*.generated-temp-file\n")
        VfsUtil.markDirtyAndRefresh(false, false, true, ignore)
        AsyncVfsEventsPostProcessorImpl.waitEventsProcessed()
        awaitUpdates()
        assertThat(repositories.filter(::isUntracked)).containsExactlyElementsOf(repositories.drop(index + 1))
        assertThat(repositories.filter { updates.getValue(it).get() > 0 }).containsExactly(target)
      }
    }
    finally {
      connection.disconnect()
    }
  }

  @ParameterizedTest
  @ValueSource(strings = [".gitignore", "global.gitignore"])
  fun `a change to an external gitignore refreshes the repository that uses it`(name: String): Unit = with(context) {
    val repo = initRepositoryWithRefFormat(usingReftable = false)
    val excludes = projectNioRoot.resolveSibling(name)
    excludes.writeText("")
    git("config core.excludesFile '${excludes.toString().replace('\\', '/')}'")
    val ignore = checkNotNull(VfsUtil.findFile(excludes, true))
    val probe = projectNioRoot.resolve("a.generated-temp-file")
    probe.writeText("test")
    processChangesOutsideIde()
    fun isUntracked() = repo.untrackedFilesHolder.retrieveUntrackedFilePaths().any { it.name == probe.fileName.toString() }
    assertThat(isUntracked()).isTrue()
    val cache = GitProjectConfigurationCache.getInstance(project)
    cache.computeCachedValue(GitProjectConfigurationCache.RepositoryConfigKey(repo.root, "core.excludesFile")) { null }

    excludes.writeText("*.generated-temp-file\n")
    VfsUtil.markDirtyAndRefresh(false, false, true, ignore)
    AsyncVfsEventsPostProcessorImpl.waitEventsProcessed()

    timeoutRunBlocking {
      waitUntil("The external excludes file hides the probe", timeout = 5.seconds) { !isUntracked() }
    }
  }

  @ParameterizedTest(name = "reftable: {0}")
  @ValueSource(booleans = [false, true])
  fun `test soft reset outside the IDE shows the staged changes`(usingReftable: Boolean): Unit = with(context) {
    val repo = initRepositoryWithRefFormat(usingReftable)
    val firstCommit = tac("first.txt")
    tac("second.txt")
    processChangesOutsideIde()
    updateChangeListManager()
    assertNoChanges()

    git("reset --soft HEAD~1")
    processChangesOutsideIde()

    assertThat(repo.currentRevision).describedAs("The repository state has the new HEAD").isEqualTo(firstCommit)
    assertChanges { added("second.txt") }
  }

  @ParameterizedTest(name = "reftable: {0}")
  @ValueSource(booleans = [false, true])
  fun `test new branch without a switch outside the IDE does not mark the root dirty`(usingReftable: Boolean): Unit = with(context) {
    val repo = initRepositoryWithRefFormat(usingReftable)
    tac("first.txt")
    processChangesOutsideIde()
    updateChangeListManager()
    assertNoChanges()

    overwrite("first.txt", "changed outside the IDE")
    git("branch other")
    processChangesOutsideIde(gitDirOf = repo)

    assertNoChanges()
    updateChangeListManager()
    assertChanges { modified("first.txt") }
  }

  @ParameterizedTest(name = "reftable: {0}")
  @ValueSource(booleans = [false, true])
  fun `test switch to a new branch outside the IDE marks the root dirty`(usingReftable: Boolean): Unit = with(context) {
    val repo = initRepositoryWithRefFormat(usingReftable)
    tac("first.txt")
    processChangesOutsideIde()
    updateChangeListManager()
    assertNoChanges()

    overwrite("first.txt", "changed outside the IDE")
    git("checkout -b other")
    processChangesOutsideIde(gitDirOf = repo)

    assertThat(repo.currentBranchName).describedAs("The repository state has the new branch").isEqualTo("other")
    assertChanges { modified("first.txt") }
  }

  @ParameterizedTest(name = "reftable: {0}")
  @ValueSource(booleans = [false, true])
  fun `test soft reset shows the staged changes after the repository updates before VFS events`(
    usingReftable: Boolean,
  ): Unit = with(context) {
    val repo = initRepositoryWithRefFormat(usingReftable)
    val firstCommit = tac("first.txt")
    tac("second.txt")
    processChangesOutsideIde()
    updateChangeListManager()
    assertNoChanges()

    git("reset --soft HEAD~1")
    repo.update()
    assertThat(repo.currentRevision).describedAs("The repository state has the new HEAD before the VFS events").isEqualTo(firstCommit)
    assertNoChanges()

    processChangesOutsideIde()

    assertChanges { added("second.txt") }
  }

  @ParameterizedTest(name = "reftable: {0}")
  @ValueSource(booleans = [false, true])
  fun `test soft reset on a detached HEAD of a linked worktree shows the staged changes`(usingReftable: Boolean): Unit = with(context) {
    initRepositoryWithRefFormat(usingReftable)
    val firstCommit = tac("first.txt")
    tac("second.txt")
    git("worktree add --detach $LINKED_WORKTREE")
    val worktreeRepo = registerRepo(project, projectNioRoot.resolve(LINKED_WORKTREE))
    processChangesOutsideIde()
    updateChangeListManager()
    assertNoChanges()

    git("reset --soft HEAD~1")
    processChangesOutsideIde()

    assertThat(worktreeRepo.currentRevision).describedAs("The repository state of the linked worktree has the new HEAD")
      .isEqualTo(firstCommit)
    assertChanges { added("second.txt") }
  }

  @ParameterizedTest(name = "reftable: {0}")
  @ValueSource(booleans = [false, true])
  fun `test soft reset on a detached linked worktree updates the holder`(usingReftable: Boolean): Unit = with(context) {
    initRepositoryWithRefFormat(usingReftable)
    val firstCommit = tac("first.txt")
    val secondCommit = tac("second.txt")
    git("worktree add --detach $LINKED_WORKTREE")
    val worktreeRepo = registerRepo(project, projectNioRoot.resolve(LINKED_WORKTREE))
    processChangesOutsideIde()
    updateChangeListManager()
    worktreeRepo.ensureWorkingTreesUpToDateForTests()
    assertThat(worktreeRepo.currentBranch).isNull()
    assertThat(worktreeRepo.workingTreeHolder.getWorkingTrees().single { it.isCurrent }.headHash).isEqualTo(secondCommit)

    git("reset --soft HEAD~1")
    processChangesOutsideIde()

    assertThat(worktreeRepo.currentRevision).isEqualTo(firstCommit)
    timeoutRunBlocking {
      waitUntil("The linked worktree holder has the new HEAD: $firstCommit", timeout = 5.seconds) {
        worktreeRepo.workingTreeHolder.getWorkingTrees().single { it.isCurrent }.headHash == firstCommit
      }
    }
  }

  /**
   * Sends the VFS events of the Git commands outside the IDE, and waits for their listeners and for the local changes.
   * It does not mark the local changes dirty.
   * With [gitDirOf], it sends only the events of the `.git` directory of this repository.
   * The VFS then does not report a change in the working tree.
   */
  private fun GitPlatformTestContext.processChangesOutsideIde(gitDirOf: GitRepository? = null) {
    VfsUtil.markDirtyAndRefresh(false, true, true, gitDirOf?.repositoryFiles?.worktreeGitDir ?: projectRoot)
    AsyncVfsEventsPostProcessorImpl.waitEventsProcessed()
    changeListManager.waitUntilRefreshed()
  }

  private companion object {
    /**
     * The directory of the linked worktree in the project root.
     */
    const val LINKED_WORKTREE = "wt"
  }
}
