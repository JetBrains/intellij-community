// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.testFramework.junit5.TestApplication
import git4idea.config.GitVersionSpecialty
import git4idea.test.GitSingleRepoContext
import git4idea.test.gitSingleRepoContextFixture
import git4idea.test.tac
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.StandardOpenOption

@TestApplication
internal class GitRepositoryHooksInfoTest {
  private val contextFixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = contextFixture.get()

  @Test
  fun `test config-based hook is found when the project has another Git`(): Unit = with(context) {
    val specialty = GitVersionSpecialty.CONFIG_BASED_HOOKS
    assumeTrue(specialty.existsIn(project), "The Git of the test is older than ${specialty.version}")

    tac("file.txt")
    Files.writeString(projectNioRoot.resolve(".git/config"), "[hook \"linter\"]\n  event = pre-commit\n  command = true\n",
                      StandardOpenOption.APPEND)

    withProjectOfAnotherGit {
      assertThat(specialty.existsIn(project)).describedAs("The Git of the project is not a Git").isFalse()

      repo.update()

      assertThat(repo.info.hooksInfo.areCommitHooksAvailable).describedAs("The Git of the root supports config-based hooks").isTrue()
    }
  }
}
