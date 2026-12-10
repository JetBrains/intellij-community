package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class HtmlVscLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "html_vsc", bundleName = TestUtil.HTML_VSC, extraBundleNames = listOf(TestUtil.CSS_VSC))

  @Test
  fun doctype() = lexer.doTest("doctype.html", "doctype_after.html")

  @Test
  fun htmlCss() = lexer.doTest("html_css.html", "html_css_after.html")
}
