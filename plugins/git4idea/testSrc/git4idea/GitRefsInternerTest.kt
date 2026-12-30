// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea

import git4idea.repo.GitRemote
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class GitRefsInternerTest {
  private fun remote(url: String) = GitRemote("origin", listOf(url), listOf(url), listOf("+refs/heads/*:refs/remotes/origin/*"), emptyList())

  @Test
  fun `equal remotes share one instance`() {
    val first = GitRefsInterner.intern(remote("https://example.com/repo.git"))
    val second = GitRefsInterner.intern(remote("https://example.com/repo.git"))
    assertSame(first, second)
  }

  @Test
  fun `a remote with an edited url gets its own instance`() {
    val first = GitRefsInterner.intern(remote("https://example.com/repo.git"))
    val edited = GitRefsInterner.intern(remote("https://example.com/moved.git"))
    assertNotSame(first, edited)
    assertSame(edited, GitRefsInterner.intern(remote("https://example.com/moved.git")))
  }

  @Test
  fun `equal remote branches share one instance`() {
    val sharedRemote = GitRefsInterner.intern(remote("https://example.com/branches.git"))
    val first = GitRefsInterner.intern(GitStandardRemoteBranch(sharedRemote, "feature/one"))
    val second = GitRefsInterner.intern(GitStandardRemoteBranch(sharedRemote, "feature/one"))
    assertSame(first, second)
    assertNotSame(first, GitRefsInterner.intern(GitStandardRemoteBranch(sharedRemote, "feature/two")))
  }

  @Test
  fun `a branch of a remote with an edited url gets its own instance`() {
    val first = GitRefsInterner.intern(GitStandardRemoteBranch(remote("https://example.com/a.git"), "main"))
    val second = GitRefsInterner.intern(GitStandardRemoteBranch(remote("https://example.com/b.git"), "main"))
    assertNotSame(first, second)
  }

  @Test
  fun `local branches of different classes keep their instances`() {
    val standard = GitRefsInterner.intern(GitStandardLocalBranch("feature/local"))
    val legacy: GitLocalBranch = GitRefsInterner.intern(GitLocalBranch("feature/local"))
    assertNotSame(standard, legacy)
    assertSame(standard, GitRefsInterner.intern(GitStandardLocalBranch("feature/local")))
    assertSame(legacy, GitRefsInterner.intern(GitLocalBranch("feature/local")))
  }

  @Test
  fun `equal tags share one instance`() {
    val first = GitRefsInterner.intern(GitTag("v1.0"))
    val second = GitRefsInterner.intern(GitTag("v1.0"))
    assertSame(first, second)
    assertNotSame(first, GitRefsInterner.intern(GitTag("v2.0")))
  }
}
