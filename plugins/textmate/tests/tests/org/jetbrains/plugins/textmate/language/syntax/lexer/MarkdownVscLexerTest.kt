package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class MarkdownVscLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "markdown_vsc", bundleName = TestUtil.MARKDOWN_VSC)

  @Test
  fun heading() = lexer.doTest("heading.md", "heading_after.md")

  @Test
  fun unknownUtf() = lexer.doTest("unknown_utf.md", "unknown_utf_after.md")

  @Test
  fun inlineBold() = lexer.doTest("inline_bold.md", "inline_bold_after.md")

  @Test
  fun links() = lexer.doTest("links.md", "links_after.md")
}
