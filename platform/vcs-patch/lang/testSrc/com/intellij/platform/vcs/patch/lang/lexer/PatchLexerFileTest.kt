// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.lexer.Lexer
import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.LexerTestCase
import com.intellij.testFramework.PlatformTestUtil
import java.nio.file.Path

/**
 * Checks the [PatchLexer] tokens of each `testData/psi/<name>.patch` file against `<name>.lexer.txt`.
 * [PatchParsingTest] reads the same input files.
 * [doTest] also checks that the lexer gives the same tokens after a restart at each token in state 0.
 */
@Suppress("DEPRECATION")
class PatchLexerFileTest : LexerTestCase() {
  override fun createLexer(): Lexer = PatchLexer()

  override fun getDirPath(): String =
    Path.of(PathManager.getHomePath()).relativize(Path.of(PlatformTestUtil.getCommunityPath(), PATCH_TEST_DATA)).toString()

  override fun getExpectedFileExtension(): String = ".lexer.txt"

  /** Keeps the leading and trailing lines of a patch, because a context line starts with a space. */
  override fun shouldTrim(): Boolean = false

  fun testGitPatch() = doFileTest("patch")
  fun testFormatPatchMail() = doFileTest("patch")
  fun testMailSeries() = doFileTest("patch")
  fun testIdeaPatch() = doFileTest("patch")
  fun testSvnPatch() = doFileTest("patch")
  fun testPlainUnifiedDiff() = doFileTest("patch")
  fun testContextDiff() = doFileTest("patch")
  fun testNewAndDeletedFile() = doFileTest("patch")
  fun testBinaryPatch() = doFileTest("patch")
  fun testRenameAndCopy() = doFileTest("patch")
  fun testQuotedPaths() = doFileTest("patch")
  fun testBareHunkHeaders() = doFileTest("patch")
  fun testHunkAtTextStart() = doFileTest("patch")
  fun testFirstLineRemoved() = doFileTest("patch")
  fun testPlusLineAtTextStart() = doFileTest("patch")
  fun testFileHeadersWithoutHunkHeader() = doFileTest("patch")
  fun testSignatureEndsHunk() = doFileTest("patch")
  fun testRemovedLineLikeFileHeader() = doFileTest("patch")
  fun testDiffLineEndsHunk() = doFileTest("patch")
  fun testTextEndsHunk() = doFileTest("patch")
  fun testEmptyLinesInHunk() = doFileTest("patch")
  fun testIndexLineEndsHunk() = doFileTest("patch")
  fun testHunkHeaderForms() = doFileTest("patch")
  fun testCombinedDiff() = doFileTest("patch")
  fun testConsecutiveDiffCommands() = doFileTest("patch")
  fun testFileHeadersWithoutHunks() = doFileTest("patch")
  fun testPlusFileHeaderOnly() = doFileTest("patch")
  fun testContextHunkEndings() = doFileTest("patch")
  fun testTextOnly() = doFileTest("patch")
  fun testIndexLineFirst() = doFileTest("patch")

  fun testEmptyText() = doTest("", "")

  fun testLineBreaksOnly() = doTest("\n\n\r\n", "WHITE_SPACE ('\\n\\n\r\\n')")

  fun testNoFinalLineBreak() = doTest("@@ -1 +1 @@\n-a", "HUNK_HEADER ('@@ -1 +1 @@')\nWHITE_SPACE ('\\n')\nREMOVED_LINE ('-a')")

  /**
   * The test data files keep `\n` only, so the line breaks `\r\n` and `\r` stay in code.
   * In a counted hunk, the token of an empty line is one line break, also `\r\n`.
   */
  fun testCrLfAndCrLineBreaks() = doTest(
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

/** The directory of the patch test data, relative to the community root. */
internal const val PATCH_TEST_DATA: String = "platform/vcs-patch/lang/testData/psi"
