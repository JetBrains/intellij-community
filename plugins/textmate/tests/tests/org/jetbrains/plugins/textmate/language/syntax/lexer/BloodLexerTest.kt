// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class BloodLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "blood", bundleName = TestUtil.BLOOD)

  @Test
  fun function() = lexer.doTest("function.blood", "function_after.blood")

  @Test
  fun strings() = lexer.doTest("strings.blood", "strings_after.blood")
}
