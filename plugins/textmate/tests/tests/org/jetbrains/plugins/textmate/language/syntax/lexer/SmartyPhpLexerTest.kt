package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class SmartyPhpLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "smarty", bundleName = TestUtil.SMARTY, extraBundleNames = listOf(TestUtil.PHP))

  @Test
  fun injection() = lexer.doTest("injection.tpl_hack", "injection_after.tpl_hack")
}
