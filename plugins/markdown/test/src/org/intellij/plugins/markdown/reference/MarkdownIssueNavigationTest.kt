// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.reference

import com.intellij.model.psi.impl.targetDeclarationAndReferenceSymbolsAndRanges
import com.intellij.navigation.SymbolNavigationService
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vcs.IssueNavigationConfiguration
import com.intellij.openapi.vcs.IssueNavigationLink
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.highlighting.hasTextAttributesKey
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class MarkdownIssueNavigationTest {
  companion object {
    private const val ISSUE_URL = "https://youtrack.jetbrains.com/issue/PRJ-555"
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  @RegistryKey(key = "ide.symbol.url.references", value = "false")
  fun `issue navigation follows Markdown context with URL references disabled`() = checkNavigation()

  @Test
  @RegistryKey(key = "ide.symbol.url.references", value = "true")
  fun `issue navigation follows Markdown context with URL references enabled`() = checkNavigation()

  private fun checkNavigation(): Unit =
    timeoutRunBlocking(timeout = 30.seconds, context = Dispatchers.EDT) {
      val configuration = IssueNavigationConfiguration.getInstance(myFixture.project)
      val originalLinks = configuration.links.toList()
      try {
        configuration.links = listOf(IssueNavigationLink("\\bPRJ-(\\d+)\\b", "https://youtrack.jetbrains.com/issue/PRJ-$1"))
        for ([source, expected] in listOf(
          "See `code` and [docs](https://example.com) then <caret>PRJ-555." to true,
          "# **<caret>PRJ-555**" to true,
          "<caret>PRJ-555\n---" to true,
          "| Issue |\n| --- |\n| <caret>PRJ-555 |" to true,
          "`<caret>PRJ-555`" to false,
          "```\n<caret>PRJ-555\n```" to false,
          "[<caret>PRJ-555](https://example.com)" to false,
          "![<caret>PRJ-555](image.png)" to false,
        )) {
          myFixture.configureByText("issue.md", source)
          val range = TextRange.from(myFixture.caretOffset, "PRJ-555".length)
          for (offset in range.startOffset until range.endOffset) {
            val [symbols, symbolRange] = targetDeclarationAndReferenceSymbolsAndRanges(myFixture.file, offset).second
            val references = symbols.flatMap { SymbolNavigationService.getInstance().getNavigationTargets(myFixture.project, it) }
              .map { it.computePresentation().presentableText to requireNotNull(symbolRange) }
            assertThat(references.filter { it.first.startsWith("https://youtrack.jetbrains.com/issue/") })
              .describedAs("Issue navigation in %s at offset %s", source, offset)
              .containsExactlyElementsOf(if (expected) listOf(ISSUE_URL to range) else emptyList())
          }
          val highlights = withContext(Dispatchers.Default) { myFixture.doHighlighting() }
            .filter { it.hasTextAttributesKey(CodeInsightColors.INACTIVE_HYPERLINK_ATTRIBUTES) }
            .map { TextRange(it.startOffset, it.endOffset) }.filter { it == range }
          assertThat(highlights).describedAs("Issue highlight in %s", source)
            .containsExactlyElementsOf(if (expected) listOf(range) else emptyList())
        }
      }
      finally {
        configuration.links = originalLinks
      }
    }
}
