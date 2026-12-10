package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class AstroLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "astro", bundleName = "astro", extraBundleNames = listOf(TestUtil.JAVASCRIPT, TestUtil.CSS))

  @Test
  fun text() = lexer.doTest("text.astro", "text_after.astro")
}
