// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.parsingFixture
import com.intellij.platform.vcs.patch.lang.PatchParserDefinition
import com.intellij.platform.vcs.patch.lang.lexer.PATCH_TEST_DATA
import com.intellij.platform.vcs.patch.lang.lexer.assertEachPatchFileHasTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Checks the [PatchFile] tree of each `testData/psi/<name>.patch` file against `<name>.txt`.
 * [com.intellij.platform.vcs.patch.lang.lexer.PatchLexerFileTest] reads the same input files.
 * Each test also expands each lazy [PatchHunk] and checks that a full reparse gives the same tree.
 */
@TestApplication
class PatchParsingTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val fixture by parsingFixture(
    projectFixture, "${PlatformTestUtil.getCommunityPath()}/$PATCH_TEST_DATA", "patch", true, PatchParserDefinition(),
  )

  @Test
  fun eachPatchFileHasTest() = assertEachPatchFileHasTest(javaClass)

  @Test
  fun testGitPatch() = doTest()

  @Test
  fun testFormatPatchMail() = doTest()

  @Test
  fun testMailSeries() = doTest()

  @Test
  fun testIdeaPatch() = doTest()

  @Test
  fun testSvnPatch() = doTest()

  @Test
  fun testPlainUnifiedDiff() = doTest()

  @Test
  fun testContextDiff() = doTest()

  @Test
  fun testNewAndDeletedFile() = doTest()

  @Test
  fun testBinaryPatch() = doTest()

  @Test
  fun testRenameAndCopy() = doTest()

  @Test
  fun testQuotedPaths() = doTest()

  @Test
  fun testBareHunkHeaders() = doTest()

  @Test
  fun testHunkAtTextStart() = doTest()

  @Test
  fun testFirstLineRemoved() = doTest()

  @Test
  fun testPlusLineAtTextStart() = doTest()

  @Test
  fun testFileHeadersWithoutHunkHeader() = doTest()

  @Test
  fun testSignatureEndsHunk() = doTest()

  @Test
  fun testRemovedLineLikeFileHeader() = doTest()

  @Test
  fun testDiffLineEndsHunk() = doTest()

  @Test
  fun testTextEndsHunk() = doTest()

  @Test
  fun testEmptyLinesInHunk() = doTest()

  @Test
  fun testIndexLineEndsHunk() = doTest()

  @Test
  fun testIndexLineBetweenHunks() = doTest()

  @Test
  fun testIndexLineAfterFileHeader() = doTest()

  @Test
  fun testUnifiedHeaderInContextSection() = doTest()

  @Test
  fun testContextHeaderInUnifiedSection() = doTest()

  @Test
  fun testHunkHeaderForms() = doTest()

  @Test
  fun testCombinedDiff() = doTest()

  @Test
  fun testConsecutiveDiffCommands() = doTest()

  @Test
  fun testFileHeadersWithoutHunks() = doTest()

  @Test
  fun testPlusFileHeaderOnly() = doTest()

  @Test
  fun testContextHunkEndings() = doTest()

  @Test
  fun testTextOnly() = doTest()

  @Test
  fun testIndexLineFirst() = doTest()

  /** Keeps the leading and trailing lines of a patch, because a context line starts with a space. */
  private fun doTest() {
    val name = fixture.testName
    val text = FileUtil.loadFile(File(fixture.fullDataPath, "$name.${fixture.fileExt}"), "UTF-8", true)
    val file = fixture.parseFile(name, text)
    fixture.checkResult(name, file)
    fixture.ensureNoErrorElements(file)
  }
}
