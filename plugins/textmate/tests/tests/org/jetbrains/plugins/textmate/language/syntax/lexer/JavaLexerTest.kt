package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class JavaLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "java", bundleName = TestUtil.JAVA)

  @Test
  fun javaUnicodeLiteral() = lexer.doTest("java_unicode_literal.java", "java_unicode_literal_after.java")

  @Test
  fun java() = lexer.doTest("java.java", "java_after.java")
}
