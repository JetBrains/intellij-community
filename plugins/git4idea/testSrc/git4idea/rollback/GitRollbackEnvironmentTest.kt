// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.rollback

import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.rollback.RollbackProgressListener
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.updateChangeListManager
import git4idea.repo.initRepositoryWithRefFormat
import git4idea.test.assertChanges
import git4idea.test.assertNoChanges
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import git4idea.test.registerRepo
import git4idea.test.tac
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.io.path.readText
import kotlin.io.path.writeText

@TestApplication
class GitRollbackEnvironmentTest {
  private val context = gitPlatformContextFixture()

  @Test
  fun `rollback restores a modification and unstages an addition in another worktree`(): Unit = with(context.get()) {
    initRepositoryWithRefFormat(usingReftable = false)
    tac("first.txt")
    git("worktree add --detach linked")
    registerRepo(project, projectNioRoot.resolve("linked"))
    val first = projectNioRoot.resolve("first.txt")
    val original = first.readText()
    first.writeText("modified")
    val added = projectNioRoot.resolve("linked/new.txt")
    added.writeText("new")
    cd(added.parent)
    git("add new.txt")
    cd(projectNioRoot)
    VfsUtil.markDirtyAndRefresh(false, true, true, projectRoot)
    updateChangeListManager()
    assertChanges {
      modified("first.txt")
      added("linked/new.txt")
    }

    val errors = mutableListOf<VcsException>()
    GitRollbackEnvironment(project).rollbackChanges(changeListManager.allChanges.toList(), errors, RollbackProgressListener.EMPTY)

    assertThat(errors).isEmpty()
    assertThat(first.readText()).isEqualTo(original)
    assertThat(added.readText()).isEqualTo("new")
    updateChangeListManager()
    assertNoChanges()
  }
}
