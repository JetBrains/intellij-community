package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class ElixirLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = TestUtil.ELIXIR, bundleName = "elixir")

  @Test
  fun simpletest() = lexer.doTest("simpleTest.ex", "simpleTest_after.ex")
}
