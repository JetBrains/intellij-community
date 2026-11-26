// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.updateChangeListManager
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl
import git4idea.test.GitPlatformTestContext
import git4idea.test.assertChanges
import git4idea.test.assertNoChanges
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import git4idea.test.tac
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Checks how [GitRepositoryUpdater] handles the changes that a Git command outside the IDE makes in the `.git` directory.
 */
@TestApplication
class GitRepositoryUpdaterTest {
  private val contextFixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = contextFixture.get()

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
}
