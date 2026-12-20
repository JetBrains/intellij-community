// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import git4idea.config.GitVersion
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class GitRebaseParamsTest {
  private val oldGit = GitVersion(2, 21, 0, 0)
  private val newGit = GitVersion(2, 22, 0, 0)

  @Test
  fun `test the version of the argument decides on the option for merges`() {
    val params = GitRebaseParams(newGit, null, null, "master", interactive = false, preserveMerges = true)

    assertThat(params.asCommandLineArguments(oldGit)).containsExactly("--preserve-merges", "master")
    assertThat(params.asCommandLineArguments(newGit)).containsExactly("--rebase-merges", "master")
  }

  @Test
  fun `test the arguments without a version use the version of the constructor`() {
    assertThat(GitRebaseParams(oldGit, null, null, "master", interactive = false, preserveMerges = true).asCommandLineArguments())
      .containsExactly("--preserve-merges", "master")
    assertThat(GitRebaseParams(newGit, null, null, "master", interactive = false, preserveMerges = true).asCommandLineArguments())
      .containsExactly("--rebase-merges", "master")
  }

  @Test
  fun `test an interactive rebase of the new Git keeps the option for merges`() {
    val params = GitRebaseParams(newGit, null, null, "master", interactive = true, preserveMerges = true)

    assertThat(params.asCommandLineArguments(newGit)).containsExactly("--interactive", "--rebase-merges", "master")
  }
}
