// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.codereview.issues

import com.intellij.collaboration.ui.codereview.issues.processIssueIdsInHtmlText
import com.intellij.collaboration.ui.codereview.issues.processIssueIdsMarkdown
import com.intellij.openapi.vcs.IssueNavigationConfiguration
import com.intellij.openapi.vcs.IssueNavigationLink
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class CodeReviewIssueIdsProcessorTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()

  @BeforeEach
  fun setUp() {
    // setup youtrack issues handling like IDEA-1234
    IssueNavigationConfiguration.getInstance(project).links = listOf(
      IssueNavigationLink("[A-Z]+\\-\\d+", "https://youtrack.jetbrains.com/issue/\$0")
    )
  }

  // IDEA-261255
  @Test
  fun `test youtrack issue substitute`() {
    val issueId = "IDEA-1234"
    val markdown = "Check youtrack issue: $issueId. Should be link"

    markdown shouldBeConvertedTo "Check youtrack issue: [$issueId](https://youtrack.jetbrains.com/issue/$issueId). Should be link"
  }

  // IDEA-278800
  @Test
  fun `test markdown with links should stay same`() {
    val markdown = "Link [hello](https://google.com) should be the same"

    markdown shouldBeConvertedTo markdown
  }

  @Test
  fun `test markdown with links and youtrack issue`() {
    val issueId = "IDEA-1234"
    val markdown = "Link [hello](https://google.com). Youtrack issue: $issueId"

    markdown shouldBeConvertedTo "Link [hello](https://google.com). Youtrack issue: [$issueId](https://youtrack.jetbrains.com/issue/$issueId)"
  }

  @Test
  fun `test link with issue inside should stay same`() {
    val issueId = "IDEA-1234"
    val markdown = "Link with issue inside: [hello](https://google.com/$issueId)"

    markdown shouldBeConvertedTo markdown
  }

  // TODO: fix IDEA-280335
  fun `markdown link name with issue inside should stay same`() {
    val issueId = "IDEA-1234"
    val markdown = "Link with issue inside: [Issue: $issueId](https://google.com)"


    markdown shouldBeConvertedTo markdown
  }

  @Test
  fun `test html text issue substitute`() {
    val html = "<body><p>Check IDEA-1234 and IDEA-5678.</p></body>"

    assertEquals(
      "<body><p>Check <a href=\"https://youtrack.jetbrains.com/issue/IDEA-1234\">IDEA-1234</a> and " +
      "<a href=\"https://youtrack.jetbrains.com/issue/IDEA-5678\">IDEA-5678</a>.</p></body>",
      processIssueIdsInHtmlText(project, html))
  }

  @Test
  fun `test html link with issue inside should stay same`() {
    val html = "<body><p><a href=\"https://youtrack.jetbrains.com/issue/IDEA-1234\">IDEA-1234</a> fixed</p></body>"

    assertEquals(html, processIssueIdsInHtmlText(project, html))
  }

  @Test
  fun `test html code with issue inside should stay same`() {
    val html = "<body><p><code>IDEA-1234</code></p><pre><code>IDEA-5678\n</code></pre></body>"

    assertEquals(html, processIssueIdsInHtmlText(project, html))
  }

  @Test
  fun `test html text issue is escaped`() {
    val html = "<p>&lt;IDEA-1234&gt;</p>"

    assertEquals("<p>&lt;<a href=\"https://youtrack.jetbrains.com/issue/IDEA-1234\">IDEA-1234</a>&gt;</p>",
                 processIssueIdsInHtmlText(project, html))
  }

  private infix fun String.shouldBeConvertedTo(expected: String) {
    val actual = processIssueIdsMarkdown(project, this)
    assertEquals(expected, actual)
  }
}