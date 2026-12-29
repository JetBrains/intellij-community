// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class CssLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "css", bundleName = TestUtil.CSS)

  @Test
  fun selectors() = lexer.doTest("selectors.css", "selectors_after.css")
}
