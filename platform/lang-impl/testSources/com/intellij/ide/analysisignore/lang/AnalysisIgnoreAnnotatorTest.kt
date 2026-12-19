// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.analysisignore.lang

import com.intellij.ide.analysisignore.ANALYSIS_IGNORE_FILE_NAME
import com.intellij.lang.LangBundle
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * Each line that the reader skips gets a warning with the reason. Supported lines and comments get none.
 */
class AnalysisIgnoreAnnotatorTest : BasePlatformTestCase() {
  fun testUnsupportedLinesGetAWarning() {
    myFixture.configureByText(ANALYSIS_IGNORE_FILE_NAME, """
      # a comment with [brackets] and a \ is no pattern
      build/
      /out/**
      **/generated/
      *.log
      ${warning("negation", "!build/keep")}
      ${warning("character.class", "log[0-9]/")}
      ${warning("escape", "\\#notes/")}
      ${warning("asterisk.run", "a/***/b")}
      ${warning("partial.double.asterisk", "a**b/")}
      ${warning("separators.only", "/")}
    """.trimIndent())
    myFixture.checkHighlighting()
  }

  fun testTrailingSpacesAreNotPartOfTheLine() {
    myFixture.configureByText(ANALYSIS_IGNORE_FILE_NAME, "build/   \n${warning("negation", "!keep/")}   \n")
    myFixture.checkHighlighting()
  }

  fun testLeadingSpacesKeepALineFromBeingANegationOrAComment() {
    // The reader takes such lines as patterns that start with a space, and it stores them.
    myFixture.configureByText(ANALYSIS_IGNORE_FILE_NAME, "  !keep/\n  # notes/\n")
    myFixture.checkHighlighting()
  }

  private fun warning(reason: String, line: String): String =
    "<warning descr=\"${LangBundle.message("analysis.ignore.unsupported.$reason")}\">$line</warning>"
}
