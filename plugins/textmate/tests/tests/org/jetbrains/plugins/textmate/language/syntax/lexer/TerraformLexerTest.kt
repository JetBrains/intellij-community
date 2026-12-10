package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class TerraformLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "terraform", bundleName = TestUtil.TERRAFORM)

  @Test
  fun module() = lexer.doTest("module.tf", "module_after.tf")

  @Test
  fun splitScopeBySpace() = lexer.doTest("split_scope_by_space.tf", "split_scope_by_space_after.tf")
}
