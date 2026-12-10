package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class MakefileLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "make", bundleName = TestUtil.MAKE)

  @Test
  fun test() = lexer.doTest("test.mk", "test_after.mk")
}
