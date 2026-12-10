package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class TurtleLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "turtle", bundleName = TestUtil.TURTLE)

  @Test
  fun localInifinityLoopProtection() = lexer.doTest("local_inifinity_loop_protection.ttl", "local_inifinity_loop_protection_after.ttl")
}
