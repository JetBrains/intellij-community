package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class RubyLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "ruby", bundleName = TestUtil.RUBY)

  @Test
  fun commentAtLineStart() = lexer.doTest("comment_at_line_start.rb", "comment_at_line_start_after.rb")
}
