// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.util.elementType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class PatchHunkHeaderTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun testParseWithCountsAndTail() {
    assertHeader("@@ -1,3 +1,4 @@ f", "1,3 1,4", "-1,3 +1,4")
  }

  @Test
  fun testParseOmittedCountsAreOne() {
    assertHeader("@@ -1 +1 @@", "1,1 1,1", "-1 +1")
  }

  @Test
  fun testParseNewFile() {
    assertHeader("@@ -0,0 +1,2 @@", "0,0 1,2", "-0,0 +1,2")
  }

  @Test
  fun testParseMalformedHeader() {
    assertNull(PatchHunkHeader.parse("@@ bad @@"))
  }

  @Test
  fun testParseNumberOutOfIntRange() {
    assertNull(PatchHunkHeader.parse("@@ -1,99999999999 +1 @@"))
  }

  @Test
  fun testParseStartAndCountWithSumOutOfIntRange() {
    assertNull(PatchHunkHeader.parse("@@ -2147483647,2 +1 @@"))
    assertNull(PatchHunkHeader.parse("@@ -1 +2147483647,1 @@"))
    assertHeader("@@ -2147483646,1 +1 @@", "2147483646,1 1,1", "-2147483646,1 +1")
  }

  @Test
  fun testParseContextHunkHeader() {
    assertNull(PatchHunkHeader.parse("*** 1,3 ****"))
  }

  @Test
  fun testBodyWithEmptyLineInTheMiddle(): Unit = timeoutRunBlocking {
    assertBody("@@ -1,4 +1,4 @@\n a\n\n-b\n+B\n c\n",
               "CONTEXT_LINE ' a'", "CONTEXT_LINE ''@19", "REMOVED_LINE '-b'", "ADDED_LINE '+B'", "CONTEXT_LINE ' c'")
  }

  @Test
  fun testBodyWithTwoEmptyLines(): Unit = timeoutRunBlocking {
    assertBody("@@ -1,4 +1,4 @@\n a\n\n\n c", "CONTEXT_LINE ' a'", "CONTEXT_LINE ''@19", "CONTEXT_LINE ''@20", "CONTEXT_LINE ' c'")
  }

  @Test
  fun testBodyIgnoresEmptyLinesAtTheEnd(): Unit = timeoutRunBlocking {
    assertBody("@@ -1,2 +1,2 @@\n a\n b\n\n\n", "CONTEXT_LINE ' a'", "CONTEXT_LINE ' b'")
  }

  @Test
  fun testBodyKeepsNoNewlineMarker(): Unit = timeoutRunBlocking {
    assertBody("@@ -1 +1 @@\n-a\n+A\n\\ No newline at end of file\n",
               "REMOVED_LINE '-a'", "ADDED_LINE '+A'", "NO_NEWLINE_MARKER '\\ No newline at end of file'")
  }

  @Test
  fun testBodyEndsAtNextFile(): Unit = timeoutRunBlocking {
    assertBody("@@ -1 +1 @@\n-a\n+A\n\ndiff --git a/b.txt b/b.txt\n--- a/b.txt\n", "REMOVED_LINE '-a'", "ADDED_LINE '+A'")
  }

  @Test
  fun testBodyEndsAtNextHunk(): Unit = timeoutRunBlocking {
    assertBody("@@ -1 +1 @@\n-a\n@@ -5 +5 @@\n-e\n", "REMOVED_LINE '-a'")
  }

  private fun assertHeader(line: String, numbers: String, numbersText: String) {
    val header = PatchHunkHeader.parse(line)!!
    assertEquals(numbers, "${header.beforeStart},${header.beforeCount} ${header.afterStart},${header.afterCount}")
    assertEquals(numbersText, header.numbersRange.substring(line))
  }

  private suspend fun assertBody(text: String, vararg expected: String) {
    val file = myFixture.configureByText("a.patch", text)
    val actual = readAction {
      val header = SyntaxTraverser.psiTraverser(file).first { it.elementType == PatchTokenTypes.HUNK_HEADER }
      PatchHunkHeader.bodyOf(header).map {
        val lineText = it.range.substring(text)
        val suffix = if (lineText.isEmpty()) "@${it.range.startOffset}" else ""
        "${it.tokenType} '$lineText'$suffix"
      }
    }
    assertEquals(expected.toList(), actual)
  }
}
