// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui

import com.intellij.openapi.components.service
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.plugins.gitlab.api.GitLabRateLimitExceededException
import org.jetbrains.plugins.gitlab.api.GitLabServerPath
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

@TestApplication
internal class GitLabCompletionRateLimitWarningsTest {
  private val firstProject = projectFixture()
  private val secondProject = projectFixture()

  private val error = GitLabRateLimitExceededException("rate limit exceeded", Clock.System.now() + 1.minutes)

  @Test
  fun `one warning covers the errors until the retry time`() {
    val warnings = firstProject.get().service<GitLabCompletionRateLimitWarnings>()
    val account = GitLabAccount(server = GitLabServerPath.DEFAULT_SERVER)

    assertEquals(listOf(true, false), List(2) { warnings.shouldWarn(account, error) })
  }

  @Test
  fun `warnings are separate for accounts and servers`() {
    val warnings = firstProject.get().service<GitLabCompletionRateLimitWarnings>()
    val server = GitLabServerPath("https://gitlab.example.com")
    val otherServer = GitLabServerPath("https://other.example.com")
    val accounts = listOf(
      GitLabAccount(id = "first", name = "user", server = server),
      GitLabAccount(id = "first", name = "renamed", server = server),
      GitLabAccount(id = "second", name = "user", server = server),
      GitLabAccount(id = "first", name = "user", server = otherServer),
    )

    assertEquals(listOf(true, false, true, true), accounts.map { warnings.shouldWarn(it, error) })
  }

  @Test
  fun `a warning in one project does not suppress another project`() {
    val account = GitLabAccount(server = GitLabServerPath.DEFAULT_SERVER)
    val first = firstProject.get().service<GitLabCompletionRateLimitWarnings>()
    val second = secondProject.get().service<GitLabCompletionRateLimitWarnings>()

    assertEquals(listOf(true, true, false, false),
                 listOf(first.shouldWarn(account, error), second.shouldWarn(account, error),
                        first.shouldWarn(account, error), second.shouldWarn(account, error)))
  }
}
