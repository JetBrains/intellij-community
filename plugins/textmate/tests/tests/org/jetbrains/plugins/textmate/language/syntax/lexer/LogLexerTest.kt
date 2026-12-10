package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class LogLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "log", bundleName = TestUtil.LOG)

  @Test
  fun log() = lexer.doTest("log.log", "log_after.log")
}
