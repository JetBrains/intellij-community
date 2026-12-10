package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class GitLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "git", bundleName = TestUtil.GIT)

  @Test
  fun commitEDITMSG() = lexer.doTest("COMMIT_EDITMSG", "COMMIT_EDITMSG_after")
}
