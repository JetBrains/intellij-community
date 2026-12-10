package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class RstLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "rst", bundleName = "restructuredtext")

  @Test
  fun nested() = lexer.doTest("nested.rst", "nested_after.rst")
}
