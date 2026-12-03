// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.status.dev

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

private const val COMMIT = "9893330f1bbb4c0a4a43dd0d7e4bd6b7a4c3e2f1"

internal class DevBuildGitTest {
  @Test
  fun `a branch with a slash`(@TempDir checkout: Path) {
    checkout.resolve(".git").createDirectories().resolve("HEAD").writeText("ref: refs/heads/darthorimar/feature\n")

    assertThat(readGitHead(checkout)).isEqualTo(GitHead("darthorimar/feature", null))
  }

  @Test
  fun `a detached HEAD gives the short commit hash`(@TempDir checkout: Path) {
    checkout.resolve(".git").createDirectories().resolve("HEAD").writeText("$COMMIT\n")

    assertThat(readGitHead(checkout)).isEqualTo(GitHead("9893330f1b", COMMIT))
  }

  @Test
  fun `a worktree follows the relative gitdir of the git file`(@TempDir root: Path) {
    root.resolve("main/.git/worktrees/wt").createDirectories().resolve("HEAD").writeText("ref: refs/heads/wt-branch\n")
    val worktree = root.resolve("wt").createDirectories()
    worktree.resolve(".git").writeText("gitdir: ../main/.git/worktrees/wt\n")

    assertThat(readGitHead(worktree)?.branch).isEqualTo("wt-branch")
  }

  @Test
  fun `a worktree follows the absolute gitdir of the git file`(@TempDir root: Path) {
    val worktreeGitDir = root.resolve("main/.git/worktrees/wt").createDirectories()
    worktreeGitDir.resolve("HEAD").writeText("ref: refs/heads/wt-branch\n")
    val worktree = root.resolve("wt").createDirectories()
    worktree.resolve(".git").writeText("gitdir: ${worktreeGitDir.toAbsolutePath()}\n")

    assertThat(readGitHead(worktree)?.branch).isEqualTo("wt-branch")
  }

  @Test
  fun `a subdirectory of the repository gives the branch of the repository`(@TempDir root: Path) {
    root.resolve(".git").createDirectories().resolve("HEAD").writeText("ref: refs/heads/master\n")

    assertThat(readGitHead(root.resolve("community").createDirectories())?.branch).isEqualTo("master")
  }

  @Test
  fun `a directory without git gives no head`(@TempDir checkout: Path) {
    assertThat(readGitHead(checkout)).isNull()
  }

  @Test
  fun `a damaged git file gives an IOException`(@TempDir checkout: Path) {
    checkout.resolve(".git").writeText("gitdir: a\u0000b\n")

    assertThrows<IOException> { readGitHead(checkout) }
  }

  @Test
  fun `a reftable repository gives no head`(@TempDir checkout: Path) {
    val gitDir = checkout.resolve(".git").createDirectories()
    gitDir.resolve("reftable").createDirectories()
    gitDir.resolve("HEAD").writeText("ref: refs/heads/.invalid\n")

    assertThat(readGitHead(checkout)).isNull()
  }

  @Test
  fun `the commit of a branch comes from its loose ref`(@TempDir checkout: Path) {
    val gitDir = checkout.resolve(".git").createDirectories()
    gitDir.resolve("HEAD").writeText("ref: refs/heads/darthorimar/feature\n")
    gitDir.resolve("refs/heads/darthorimar").createDirectories().resolve("feature").writeText("$COMMIT\n")

    assertThat(readGitHead(checkout)?.commit).isEqualTo(COMMIT)
  }

  @Test
  fun `a symbolic ref gives no commit`(@TempDir checkout: Path) {
    val gitDir = checkout.resolve(".git").createDirectories()
    gitDir.resolve("HEAD").writeText("ref: refs/heads/alias\n")
    gitDir.resolve("refs/heads").createDirectories().resolve("alias").writeText("ref: refs/heads/main\n")

    assertThat(readGitHead(checkout)).isEqualTo(GitHead("alias", null))
  }

  @Test
  fun `the commit of a branch comes from the packed refs if the branch has no loose ref`(@TempDir checkout: Path) {
    val gitDir = checkout.resolve(".git").createDirectories()
    gitDir.resolve("HEAD").writeText("ref: refs/heads/master\n")
    gitDir.resolve("packed-refs").writeText("""
      # pack-refs with: peeled fully-peeled sorted
      1111111111111111111111111111111111111111 refs/heads/master-old
      2222222222222222222222222222222222222222 refs/remotes/origin/refs/heads/master
      $COMMIT refs/heads/master
      3333333333333333333333333333333333333333 refs/tags/v1
      ^4444444444444444444444444444444444444444
    """.trimIndent())

    assertThat(readGitHead(checkout)?.commit).isEqualTo(COMMIT)
  }

  @Test
  fun `the git files can have CRLF line ends`(@TempDir checkout: Path) {
    val gitDir = checkout.resolve(".git").createDirectories()
    gitDir.resolve("HEAD").writeText("ref: refs/heads/master\r\n")
    gitDir.resolve("packed-refs").writeText("$COMMIT refs/heads/master\r\n")

    assertThat(readGitHead(checkout)).isEqualTo(GitHead("master", COMMIT))
  }

  @Test
  fun `the commit of a worktree branch comes from the common git directory`(@TempDir root: Path) {
    val mainGitDir = root.resolve("main/.git")
    val worktreeGitDir = mainGitDir.resolve("worktrees/wt").createDirectories()
    worktreeGitDir.resolve("HEAD").writeText("ref: refs/heads/wt-branch\n")
    worktreeGitDir.resolve("commondir").writeText("../..\n")
    mainGitDir.resolve("refs/heads").createDirectories().resolve("wt-branch").writeText("$COMMIT\n")
    val worktree = root.resolve("wt").createDirectories()
    worktree.resolve(".git").writeText("gitdir: ../main/.git/worktrees/wt\n")

    assertThat(readGitHead(worktree)?.commit).isEqualTo(COMMIT)
  }

  @Test
  fun `a branch without a commit gives no commit`(@TempDir checkout: Path) {
    checkout.resolve(".git").createDirectories().resolve("HEAD").writeText("ref: refs/heads/master\n")

    assertThat(readGitHead(checkout)).isEqualTo(GitHead("master", null))
  }

  @Test
  fun `the commit subject is the first line of the commit message`(@TempDir checkout: Path) {
    git(checkout, "init")
    git(checkout, "commit", "--allow-empty", "-m", "Fix the widget padding\n\nThe icon ignores the border.")

    assertThat(readCommitSubject(checkout, git(checkout, "rev-parse", "HEAD"))).isEqualTo("Fix the widget padding")
  }

  @Test
  fun `the commit subject keeps the characters that are not ASCII`(@TempDir checkout: Path) {
    git(checkout, "init")
    git(checkout, "commit", "--allow-empty", "-m", "Исправить отступ · ✓")

    assertThat(readCommitSubject(checkout, git(checkout, "rev-parse", "HEAD"))).isEqualTo("Исправить отступ · ✓")
  }

  @Test
  fun `the commit subject has no signature check if the git config shows the signatures`(@TempDir root: Path) {
    val key = root.resolve("key")
    val keygen = try {
      ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString()).redirectErrorStream(true).start()
    }
    catch (_: IOException) {
      Assumptions.abort<Nothing>("ssh-keygen is not available")
    }
    check(keygen.waitFor(10, TimeUnit.SECONDS) && keygen.exitValue() == 0) { "ssh-keygen failed" }
    val checkout = root.resolve("checkout").createDirectories()
    git(checkout, "init")
    git(checkout, "-c", "gpg.format=ssh", "-c", "user.signingkey=$key", "commit", "-S", "--allow-empty", "-m", "Signed subject")
    git(checkout, "config", "log.showSignature", "true")

    assertThat(readCommitSubject(checkout, git(checkout, "rev-parse", "HEAD"))).isEqualTo("Signed subject")
  }

  @Test
  fun `a commit that the repository does not have gives no subject`(@TempDir checkout: Path) {
    git(checkout, "init")

    assertThat(readCommitSubject(checkout, COMMIT)).isNull()
  }
}

private fun git(directory: Path, vararg args: String): String {
  val command = listOf("git", "-c", "user.name=Test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false") + args
  val process = ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start()
  val output = process.inputStream.readAllBytes().toString(Charsets.UTF_8).trim()
  check(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.joinToString(" ")} failed: $output" }
  return output
}
