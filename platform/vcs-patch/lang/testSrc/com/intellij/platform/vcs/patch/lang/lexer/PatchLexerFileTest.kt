// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.lexerFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import org.junit.jupiter.api.Test

/**
 * Checks the [PatchLexer] tokens of each `testData/psi/<name>.patch` file against `<name>.lexer.txt`.
 * [com.intellij.platform.vcs.patch.lang.psi.PatchParsingTest] reads the same input files.
 * Each test also checks that the lexer gives the same tokens after a restart at each token in state 0.
 * The fixture keeps the leading and trailing lines of a patch, because a context line starts with a space.
 */
@TestFixtures
class PatchLexerFileTest {
  private val fixture by lexerFixture("${PlatformTestUtil.getCommunityPath()}/$PATCH_TEST_DATA", ".lexer.txt", trimTestData = false) {
    PatchLexer()
  }

  @Test
  fun eachPatchFileHasTest() = assertEachPatchFileHasTest(javaClass)

  @Test
  fun testGitPatch() = fixture.doFileTest("patch")

  @Test
  fun testFormatPatchMail() = fixture.doFileTest("patch")

  @Test
  fun testMailSeries() = fixture.doFileTest("patch")

  @Test
  fun testIdeaPatch() = fixture.doFileTest("patch")

  @Test
  fun testSvnPatch() = fixture.doFileTest("patch")

  @Test
  fun testPlainUnifiedDiff() = fixture.doFileTest("patch")

  @Test
  fun testContextDiff() = fixture.doFileTest("patch")

  @Test
  fun testNewAndDeletedFile() = fixture.doFileTest("patch")

  @Test
  fun testBinaryPatch() = fixture.doFileTest("patch")

  @Test
  fun testRenameAndCopy() = fixture.doFileTest("patch")

  @Test
  fun testQuotedPaths() = fixture.doFileTest("patch")

  @Test
  fun testBareHunkHeaders() = fixture.doFileTest("patch")

  @Test
  fun testHunkAtTextStart() = fixture.doFileTest("patch")

  @Test
  fun testFirstLineRemoved() = fixture.doFileTest("patch")

  @Test
  fun testPlusLineAtTextStart() = fixture.doFileTest("patch")

  @Test
  fun testFileHeadersWithoutHunkHeader() = fixture.doFileTest("patch")

  @Test
  fun testSignatureEndsHunk() = fixture.doFileTest("patch")

  @Test
  fun testRemovedLineLikeFileHeader() = fixture.doFileTest("patch")

  @Test
  fun testDiffLineEndsHunk() = fixture.doFileTest("patch")

  @Test
  fun testTextEndsHunk() = fixture.doFileTest("patch")

  @Test
  fun testEmptyLinesInHunk() = fixture.doFileTest("patch")

  @Test
  fun testIndexLineEndsHunk() = fixture.doFileTest("patch")

  @Test
  fun testIndexLineBetweenHunks() = fixture.doFileTest("patch")

  @Test
  fun testIndexLineAfterFileHeader() = fixture.doFileTest("patch")

  @Test
  fun testUnifiedHeaderInContextSection() = fixture.doFileTest("patch")

  @Test
  fun testContextHeaderInUnifiedSection() = fixture.doFileTest("patch")

  @Test
  fun testHunkHeaderForms() = fixture.doFileTest("patch")

  @Test
  fun testCombinedDiff() = fixture.doFileTest("patch")

  @Test
  fun testConsecutiveDiffCommands() = fixture.doFileTest("patch")

  @Test
  fun testFileHeadersWithoutHunks() = fixture.doFileTest("patch")

  @Test
  fun testPlusFileHeaderOnly() = fixture.doFileTest("patch")

  @Test
  fun testContextHunkEndings() = fixture.doFileTest("patch")

  @Test
  fun testTextOnly() = fixture.doFileTest("patch")

  @Test
  fun testIndexLineFirst() = fixture.doFileTest("patch")

  @Test
  fun testEmptyText() = fixture.doTest("", "")

  @Test
  fun testLineBreaksOnly() = fixture.doTest("\n\n\r\n", "WHITE_SPACE ('\\n\\n\r\\n')")

  @Test
  fun testNoFinalLineBreak() = fixture.doTest("@@ -1 +1 @@\n-a", "HUNK_HEADER ('@@ -1 +1 @@')\nWHITE_SPACE ('\\n')\nREMOVED_LINE ('-a')")

  /**
   * The test data files keep `\n` only, so the line breaks `\r\n` and `\r` stay in code.
   * In a counted hunk, the token of an empty line is one line break, also `\r\n`.
   */
  @Test
  fun testCrLfAndCrLineBreaks() = fixture.doTest(
    "--- a.txt\r\n+++ a.txt\r\n@@ -1,3 +1,3 @@\r\n-a\r+b\r\n\r\n context\r\n",
    """
    |FILE_HEADER ('--- a.txt')
    |WHITE_SPACE ('${"\r"}\n')
    |FILE_HEADER ('+++ a.txt')
    |WHITE_SPACE ('${"\r"}\n')
    |HUNK_HEADER ('@@ -1,3 +1,3 @@')
    |WHITE_SPACE ('${"\r"}\n')
    |REMOVED_LINE ('-a')
    |WHITE_SPACE ('${"\r"}')
    |ADDED_LINE ('+b')
    |WHITE_SPACE ('${"\r"}\n')
    |CONTEXT_LINE ('${"\r"}\n')
    |CONTEXT_LINE (' context')
    |WHITE_SPACE ('${"\r"}\n')
    """.trimMargin(),
  )
}
