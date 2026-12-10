package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class FSharpLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "fsharp", bundleName = TestUtil.FSHARP, extraBundleNames = listOf(TestUtil.HTML_VSC, TestUtil.MARKDOWN_VSC))

  @Test
  fun test() = lexer.doTest("test.fs", "test_after.fs")
}
