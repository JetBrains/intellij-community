package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class MarkdownBloggingLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "markdown_blogging", bundleName = TestUtil.MARKDOWN_BLOGGING, extraBundleNames = listOf(TestUtil.MARKDOWN_TEXTMATE))

  @Test
  fun ruby12703() = lexer.doTest("ruby12703.blog.md", "ruby12703_after.blog.md")
}
