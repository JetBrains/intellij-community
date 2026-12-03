// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.formatting

import com.intellij.application.options.CodeStyle
import com.intellij.codeInspection.incorrectFormatting.detectFormattingChanges
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.opentest4j.AssertionFailedError

@TestApplication
class FormattingChangesTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testDetectFormattingChangesIn(): Unit = timeoutRunBlocking {
    val original = """
      |<root>
      |  <child  attr="foo"/>
      |</root>
    """.trimMargin()
    val formatted = """
      |<root>
      |	<child attr="foo"/>
      |</root>
    """.trimMargin()
    myFixture.configureByText("basic.xml", original)
    CodeStyle.getSettings(myFixture.file).getCommonSettings("XML").indentOptions!!.apply {
      USE_TAB_CHARACTER = true
      TAB_SIZE = 4
    }
    val changes = readAction { detectFormattingChanges(myFixture.file) }
    if (changes == null) throw AssertionFailedError()
    assertEquals(StringUtil.convertLineSeparators(original.trim()), StringUtil.convertLineSeparators(changes.preFormatText.toString().trim()))
    assertEquals(StringUtil.convertLineSeparators(formatted.trim()), StringUtil.convertLineSeparators(changes.postFormatText.toString().trim()))
    assertEquals(2, changes.mismatches.size)
    changes.mismatches[0].run {
      // the '\n' before indentation is included, it is a single continuous segment of whitespaces
      assertEquals(TextRange(6, 9), preFormatRange)
      assertEquals(TextRange(6, 8), postFormatRange)
    }
    changes.mismatches[1].run {
      assertEquals(TextRange(15, 17), preFormatRange)
      assertEquals(TextRange(14, 15), postFormatRange)
    }
  }
}