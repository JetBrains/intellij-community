// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeHighlighting

import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
class CustomFileTypeInspectionTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testSpellChecking() {
    myFixture.configureByText("a.hs", """

infixl -- keyword
<TYPO descr="Typo: In word 'sdaf'">sdaf</TYPO> -- identifier
"<TYPO descr="Typo: In word 'infixl'">infixl</TYPO> in string"
-- <TYPO descr="Typo: In word 'infixl'">infixl</TYPO> in line comment
{- <TYPO descr="Typo: In word 'infixl'">infixl</TYPO> in block comment -}
""")
    myFixture.enableInspections(GrazieSpellCheckingInspection())
    myFixture.checkHighlighting()
  }

}