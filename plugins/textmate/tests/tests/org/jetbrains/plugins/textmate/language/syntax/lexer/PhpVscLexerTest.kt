package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class PhpVscLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "php_vsc", bundleName = TestUtil.PHP_VSC, extraBundleNames = listOf(TestUtil.HTML_VSC, TestUtil.CSS_VSC))

  @Test
  fun htmlCss() = lexer.doTest("html_css.php_vsc", "html_css_after.php_vsc")

  @Test
  fun escapeSymbol() = lexer.doTest("escape_symbol.php_vsc", "escape_symbol_after.php_vsc")

  @Test
  fun slow() = lexer.doTest("slow.php_vsc", "slow_after.php_vsc")

  @Test
  fun empty() = lexer.doTest("empty.php_vsc", "empty_after.php_vsc")
}
