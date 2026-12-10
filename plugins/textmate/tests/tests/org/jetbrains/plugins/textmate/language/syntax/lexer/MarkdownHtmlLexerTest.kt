package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class MarkdownHtmlLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "markdown_html", bundleName = TestUtil.MARKDOWN_TEXTMATE, extraBundleNames = listOf(TestUtil.HTML))

  @Test
  fun heading() = lexer.doTest("heading.md", "heading_after.md")
}
