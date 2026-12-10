package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class YamlLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "yaml", bundleName = "yaml")

  @Test
  fun test() = lexer.doTest("pnpm-lock.yaml", "pnpm-lock.txt")
}
