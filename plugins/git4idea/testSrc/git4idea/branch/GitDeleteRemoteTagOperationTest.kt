// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import com.intellij.notification.NotificationType
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.assertSuccessfulNotification
import git4idea.repo.GitRepository
import git4idea.test.GitPlatformTestContext
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import git4idea.test.last
import git4idea.test.setupRepositories
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

@TestApplication
internal class GitDeleteRemoteTagOperationTest {
  private val fixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = fixture.get()

  private lateinit var repo: GitRepository
  private lateinit var parent: Path

  @BeforeEach
  fun setUp(): Unit = with(context) {
    val repositories = setupRepositories(projectPath, "parent", "bro")
    repo = repositories.projectRepo
    parent = repositories.parent
  }

  @Test
  fun `test delete a tag on one remote`(): Unit = with(context) {
    pushTag()

    deleteRemoteTag()

    assertSuccessfulNotification("<b>Deleted Tag on Remote:</b> v1")
  }

  @Test
  fun `test delete a tag on several remotes`(): Unit = with(context) {
    pushTag()
    repo.git("remote add upstream '${parent.invariantSeparatorsPathString}'")

    deleteRemoteTag()

    assertSuccessfulNotification("<b>Deleted Tag on Remotes:</b> v1")
  }

  @Test
  fun `test delete a tag that the remote does not have`(): Unit = with(context) {
    deleteRemoteTag()

    assertSuccessfulNotification("<b>Tag Doesn't Exist on Remote:</b> v1")
  }

  @Test
  fun `test unreachable remote gives only an error`(): Unit = with(context) {
    pushTag()
    repo.git("remote set-url origin '${testNioRoot.resolve("missing").invariantSeparatorsPathString}'")

    deleteRemoteTag()

    val notification = vcsNotifier.notifications.single()
    assertThat(notification.type).isEqualTo(NotificationType.ERROR)
    assertThat(notification.title).isEqualTo("Failed to delete tag v1 on Remote")
  }

  private fun pushTag() {
    repo.git("tag v1")
    repo.git("push origin v1")
  }

  private fun deleteRemoteTag(): Unit = with(context) {
    GitBranchWorker(project, git, GitBranchWorkerTest.TestUiHandler(project)).deleteRemoteTag("v1", mapOf(repo to repo.last()))
  }
}
