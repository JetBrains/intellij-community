package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class MarkdownLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "markdown", bundleName = TestUtil.MARKDOWN_TEXTMATE)

  @Test
  fun headerAfterParagraph() = lexer.doTest("header_after_paragraph.md", "header_after_paragraph_after.md")

  @Test
  fun paragraph() = lexer.doTest("paragraph.md", "paragraph_after.md")

  @Test
  fun headers() = lexer.doTest("headers.md", "headers_after.md")

  @Test
  fun newLineRequiredBug() = lexer.doTest("new_line_required_bug.md", "new_line_required_bug_after.md")

  @Test
  fun numberedList() = lexer.doTest("numbered_list.md", "numbered_list_after.md")

  @Test
  fun link() = lexer.doTest("link.md", "link_after.md")

  @Test
  fun code() = lexer.doTest("code.md", "code_after.md")

  @Test
  fun unknownUtf() = lexer.doTest("unknown_utf.md", "unknown_utf_after.md")

  @Test
  fun inlineBold() = lexer.doTest("inline_bold.md", "inline_bold_after.md")

  @Test
  fun cyrillic() = lexer.doTest("cyrillic.md", "cyrillic_after.md")
}
