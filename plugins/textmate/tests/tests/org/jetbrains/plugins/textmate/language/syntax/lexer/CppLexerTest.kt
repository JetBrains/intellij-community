package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class CppLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "cpp", bundleName = "cpp")

  @Test
  fun test() = lexer.doTest("test.cc", "test_after.cc")

  @Test
  fun typePrimitiveCapture() = lexer.doTest("typePrimitiveCapture.cpp", "typePrimitiveCapture_after.cpp")

  @Test
  fun numericCapture() = lexer.doTest("numericCapture.cpp", "numericCapture_after.cpp")
}
