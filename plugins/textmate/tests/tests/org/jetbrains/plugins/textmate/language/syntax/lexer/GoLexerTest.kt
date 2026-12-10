package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class GoLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "go", bundleName = TestUtil.GO)

  @Test
  fun test() = lexer.doTest("test.go", "test_after.go")
}
