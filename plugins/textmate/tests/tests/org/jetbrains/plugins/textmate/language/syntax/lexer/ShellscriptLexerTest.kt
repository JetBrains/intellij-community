package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class ShellscriptLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "shellscript", bundleName = TestUtil.SHELLSCRIPT)

  @Test
  fun case() = lexer.doTest("case.sh", "case_after.sh")

  @Test
  fun comment() = lexer.doTest("comment.sh", "comment_after.sh")

  @Test
  fun heredoc() = lexer.doTest("heredoc.sh", "heredoc_after.sh")

  @Test
  fun functionDefinition() = lexer.doTest("function_definition.sh", "function_definition_after.sh")
}
