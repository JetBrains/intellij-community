// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import com.intellij.notification.Notification
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.assertSuccessfulNotification
import git4idea.i18n.GitBundle
import git4idea.repo.GitRepository
import git4idea.test.GitPlatformTestContext
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import git4idea.test.setupRepositories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class GitDeleteTagOperationTest {
  private val fixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = fixture.get()

  private lateinit var repo: GitRepository

  @BeforeEach
  fun setUp(): Unit = with(context) {
    repo = setupRepositories(projectPath, "parent", "bro").projectRepo
  }

  @Test
  fun `test restore an annotated tag`() {
    repo.git("tag -a v1 -m 'Release notes'")
    val tagObject = repo.git("rev-parse refs/tags/v1")

    deleteTagAndClick(RESTORE)

    assertThat(repo.git("rev-parse refs/tags/v1")).isEqualTo(tagObject)
  }

  @Test
  fun `test restore a lightweight tag`() {
    repo.git("tag v1")

    deleteTagAndClick(RESTORE)

    assertThat(repo.git("rev-parse refs/tags/v1")).isEqualTo(repo.git("rev-parse HEAD"))
  }

  @Test
  fun `test delete an annotated tag on remote`() {
    repo.git("tag -a v1 -m 'Release notes'")
    repo.git("push origin v1")

    deleteTagAndClick(DELETE_ON_REMOTE)

    assertThat(repo.git("ls-remote --tags origin")).isEmpty()
  }

  @Test
  fun `test delete a lightweight tag on remote`() {
    repo.git("tag v1")
    repo.git("push origin v1")

    deleteTagAndClick(DELETE_ON_REMOTE)

    assertThat(repo.git("ls-remote --tags origin")).isEmpty()
  }

  private fun deleteTagAndClick(actionText: String): Unit = with(context) {
    GitBranchWorker(project, git, GitBranchWorkerTest.TestUiHandler(project)).deleteTag("v1", listOf(repo))
    assertThat(repo.git("tag -l v1")).isEmpty()

    val notification = assertSuccessfulNotification("<b>Deleted Tag:</b> v1", actions = listOf(RESTORE, DELETE_ON_REMOTE))
    val action = notification.actions.single { it.templatePresentation.text == actionText }
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        Notification.fire(notification, action, null)
      }
    }
  }

  private companion object {
    val RESTORE: String = GitBundle.message("action.NotificationAction.GitDeleteTagOperation.text.restore")
    val DELETE_ON_REMOTE: String = GitBundle.message("delete.tag.operation.delete.on.remote", 1)
  }
}
