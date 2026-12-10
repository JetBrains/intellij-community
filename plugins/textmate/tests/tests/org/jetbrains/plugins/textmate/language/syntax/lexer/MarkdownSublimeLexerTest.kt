package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class MarkdownSublimeLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "markdown_sublime", bundleName = TestUtil.MARKDOWN_SUBLIME)

  @Test
  fun infinityLoopBundleBug() = lexer.doTest("infinity_loop_bundle_bug.md", "infinity_loop_bundle_bug_after.md")
}
