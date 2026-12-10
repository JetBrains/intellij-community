package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class PhpHtmlLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "php", bundleName = TestUtil.PHP, extraBundleNames = listOf(TestUtil.HTML))

  @Test
  fun injection() = lexer.doTest("injection.php_hack", "injection_after.php_hack")
}
