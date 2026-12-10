package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class BatLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "bat", bundleName = TestUtil.BAT)

  @Test
  fun bat() = lexer.doTest("bat.bat_hack", "bat_after.bat_hack")
}
