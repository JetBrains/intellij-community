package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class ColdFusionLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "coldfusion", bundleName = TestUtil.COLD_FUSION)

  @Test
  fun coldfusion() = lexer.doTest("coldfusion.cfm", "coldfusion_after.cfm")
}
