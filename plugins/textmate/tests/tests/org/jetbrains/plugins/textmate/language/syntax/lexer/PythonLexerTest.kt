package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class PythonLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "python", bundleName = TestUtil.PYTHON)

  @Test
  fun selfpointer() = lexer.doTest("selfpointer.py", "selfpointer_after.py")

  @Test
  fun dictionary() = lexer.doTest("dictionary.py", "dictionary_after.py")
}
