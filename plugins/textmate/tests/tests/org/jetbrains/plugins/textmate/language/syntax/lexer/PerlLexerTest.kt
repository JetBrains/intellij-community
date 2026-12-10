package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class PerlLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "perl", bundleName = TestUtil.PERL)

  @Test
  fun perl() = lexer.doTest("perl.pl", "perl_after.pl")

  @Test
  fun regex() = lexer.doTest("regex.pl", "regex_after.pl")
}
