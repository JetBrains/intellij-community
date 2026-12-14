// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.vcs.patch.lang.lexer.PATCH_TEST_DATA
import com.intellij.platform.vcs.patch.lang.PatchParserDefinition
import com.intellij.testFramework.ParsingTestCase
import com.intellij.testFramework.PlatformTestUtil
import java.io.File

/**
 * Checks the [PatchFile] tree of each `testData/psi/<name>.patch` file against `<name>.txt`.
 * [com.intellij.platform.vcs.patch.lang.lexer.PatchLexerFileTest] reads the same input files.
 * [doTest] also expands each lazy [PatchHunk] and checks that a full reparse gives the same tree.
 */
class PatchParsingTest : ParsingTestCase("", "patch", true, PatchParserDefinition()) {
  override fun getTestDataPath(): String = "${PlatformTestUtil.getCommunityPath()}/$PATCH_TEST_DATA"

  /** Keeps the leading and trailing lines of a patch, because a context line starts with a space. */
  override fun loadFile(name: String): String = FileUtil.loadFile(File(testDataPath, name), "UTF-8", true)

  fun testGitPatch() = doTest(true, true)
  fun testFormatPatchMail() = doTest(true, true)
  fun testMailSeries() = doTest(true, true)
  fun testIdeaPatch() = doTest(true, true)
  fun testSvnPatch() = doTest(true, true)
  fun testPlainUnifiedDiff() = doTest(true, true)
  fun testContextDiff() = doTest(true, true)
  fun testNewAndDeletedFile() = doTest(true, true)
  fun testBinaryPatch() = doTest(true, true)
  fun testRenameAndCopy() = doTest(true, true)
  fun testQuotedPaths() = doTest(true, true)
  fun testBareHunkHeaders() = doTest(true, true)
  fun testHunkAtTextStart() = doTest(true, true)
  fun testFirstLineRemoved() = doTest(true, true)
  fun testPlusLineAtTextStart() = doTest(true, true)
  fun testFileHeadersWithoutHunkHeader() = doTest(true, true)
  fun testSignatureEndsHunk() = doTest(true, true)
  fun testRemovedLineLikeFileHeader() = doTest(true, true)
  fun testDiffLineEndsHunk() = doTest(true, true)
  fun testTextEndsHunk() = doTest(true, true)
  fun testEmptyLinesInHunk() = doTest(true, true)
  fun testIndexLineEndsHunk() = doTest(true, true)
  fun testHunkHeaderForms() = doTest(true, true)
  fun testCombinedDiff() = doTest(true, true)
  fun testConsecutiveDiffCommands() = doTest(true, true)
  fun testFileHeadersWithoutHunks() = doTest(true, true)
  fun testPlusFileHeaderOnly() = doTest(true, true)
  fun testContextHunkEndings() = doTest(true, true)
  fun testTextOnly() = doTest(true, true)
  fun testIndexLineFirst() = doTest(true, true)
}
