// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.toolwindow

import com.intellij.collaboration.api.HttpStatusErrorException
import com.intellij.testFramework.junit5.TestApplication
import git4idea.remote.hosting.ui.RepositoryAndAccountSelectorViewModel.Error.SubmissionError
import io.mockk.mockk
import org.jetbrains.plugins.gitlab.api.GitLabRateLimitExceededException
import org.jetbrains.plugins.gitlab.authentication.GitLabLoginSource
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * A new login can't help with a rate limit, so the error of the selector doesn't offer it.
 */
@TestApplication
internal class GitLabSelectorErrorStatusPresenterTest {
  private val presenter = GitLabSelectorErrorStatusPresenter(mockk(), mockk(), mockk(), GitLabLoginSource.UNKNOWN) {}

  @Test
  fun `a rate limit error offers no login`() {
    val error = submissionError(GitLabRateLimitExceededException("rate limit exceeded", null))

    assertNull(presenter.getErrorAction(error))
  }

  @Test
  fun `a rate limit error tells to try again later`() {
    val error = submissionError(GitLabRateLimitExceededException("rate limit exceeded", null))

    assertEquals("GitLab API rate limit exceeded. Try again later", presenter.getErrorDescription(error))
  }

  @Test
  fun `an authentication error offers a login`() {
    val error = submissionError(HttpStatusErrorException("request", 401, null))

    assertNotNull(presenter.getErrorAction(error))
  }

  private fun submissionError(exception: Throwable): SubmissionError = SubmissionError(mockk(), GitLabAccount(), exception)
}
