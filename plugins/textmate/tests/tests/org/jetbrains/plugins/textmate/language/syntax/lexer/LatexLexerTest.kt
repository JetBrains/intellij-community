package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class LatexLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "latex", bundleName = TestUtil.LATEX)

  @Test
  fun text() = lexer.doTest("text.tex", "text_after.tex")
}
