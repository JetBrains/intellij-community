// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.reparse

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.impl.BlockSupportImpl
import com.intellij.psi.impl.ChangedPsiRangeUtil
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/** Checks the reparse of a [PatchHunk] or a [PatchFileSection] alone, and the lazy hunk nodes. */
@TestApplication
class PatchBlockReparseTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private val project get() = myFixture.project

  private val checker get() = PatchReparseChecker(myFixture)

  @Test
  fun testParserLeavesHunksUnparsed(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, TWO_SECTION_PATCH, 0, false, false)
      val hunks = file.node.getChildren(null)
        .flatMap { if (it.elementType == PatchTokenTypes.FILE_SECTION) it.getChildren(null).asList() else listOf(it) }
        .filter { it.elementType == PatchTokenTypes.HUNK }
      assertEquals(3, hunks.size)
      assertTrue(hunks.all { it is LazyParseableElement && !it.isParsed })
    }
  }

  /** The hunk nodes of the file level and of each section. The search does not go into a hunk, so it does not lex it. */
  private fun unparsedHunks(file: PsiFileImpl): List<ASTNode> =
    file.node.getChildren(null)
      .flatMap { if (it.elementType == PatchTokenTypes.FILE_SECTION) it.getChildren(null).asList() else listOf(it) }
      .filter { it.elementType == PatchTokenTypes.HUNK }

  @Test
  fun testFullReparseKeepsHunksWithSameText(): Unit = timeoutRunBlocking {
    val file = checker.configure(TWO_SECTION_PATCH)
    val lastHunk = readAction { hunksOf(file).last() }

    checker.edit(file, 0, 1, "", Reparse.FULL)
    readAction { assertSame(lastHunk, hunksOf(file).last()) }
  }

  @Test
  fun testLineEditInHunkHeaderKeepsHunkBeforeUnparsed(): Unit = timeoutRunBlocking {
    checkNeighborHunkStaysUnparsed(anchor = "@@ -5,1", shift = 4, neighbor = 0)
  }

  @Test
  fun testLineEditAfterHunkKeepsHunkUnparsed(): Unit = timeoutRunBlocking {
    checkNeighborHunkStaysUnparsed(anchor = "diff --git a/b.txt", shift = 5, neighbor = 1)
  }

  /** Changes one char of the line at [anchor], and checks that the line reparse does not lex the hunk [neighbor]. */
  private suspend fun checkNeighborHunkStaysUnparsed(anchor: String, shift: Int, neighbor: Int) {
    val offset = TWO_SECTION_PATCH.indexOf(anchor) + shift
    val reparsed = reparseKeepingHunkUnparsed(TWO_SECTION_PATCH, offset, deleted = 1, insert = "7", neighbor = neighbor)
    assertInstanceOf(LeafElement::class.java, reparsed)
  }

  /**
   * Replaces [deleted] chars at [offset] of [text] with [insert] in a file without a document, and checks that the
   * reparse does not lex the hunk [neighbor]. Returns the old node of the reparse.
   */
  private suspend fun reparseKeepingHunkUnparsed(text: String, offset: Int, deleted: Int, insert: String, neighbor: Int): ASTNode? =
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, text, 0, false, false) as PsiFileImpl
      val hunk = unparsedHunks(file)[neighbor] as LazyParseableElement
      assertFalse(hunk.isParsed, "The hunk $neighbor is parsed before the edit")
      val newText = StringBuilder(text).replace(offset, offset + deleted, insert).toString()
      val range = ChangedPsiRangeUtil.getChangedPsiRange(file, file.treeElement!!, newText)!!
      val reparsed = BlockSupportImpl.reparseIncrementally(file, file.node, range, newText)?.oldNode
      assertFalse(hunk.isParsed, "The reparse lexes the hunk $neighbor")
      reparsed
    }

  /** The new line takes the spare count of the first hunk, so the lexer state after the hunk changes. */
  @Test
  fun testHunkReparseWithNewEndStateKeepsNextHunkUnparsed(): Unit = timeoutRunBlocking {
    val text = TWO_SECTION_PATCH.replace("@@ -1,2 +1,2 @@", "@@ -1,2 +1,3 @@")
    val reparsed = reparseKeepingHunkUnparsed(text, text.indexOf("-b"), deleted = 0, insert = "+x\n", neighbor = 1)
    assertEquals(PatchTokenTypes.HUNK, reparsed?.elementType)
    assertEquals("@@ -1,2 +1,3 @@\n a\n-b\n+B", readAction { reparsed!!.text }, "The old text of the reparsed hunk")
  }

  @Test
  fun testAddAndRemoveLineInsideHunk(): Unit = timeoutRunBlocking {
    // The first hunk has a spare count, so the new line stays in it.
    val file = checker.configure(TWO_SECTION_PATCH.replace("@@ -1,2 +1,2 @@", "@@ -1,2 +1,3 @@"))
    val hunks = readAction { hunksOf(file) }

    checker.edit(file, readAction { file.text }.indexOf("-b"), 0, "+x\n", Reparse.HUNK)
    val hunksAfterAdd = readAction { hunksOf(file) }
    assertSame(hunks[1], hunksAfterAdd[1])
    assertSame(hunks[2], hunksAfterAdd[2])

    checker.edit(file, readAction { file.text }.indexOf("-c"), 3, "", Reparse.HUNK)
    val hunksAfterRemove = readAction { hunksOf(file) }
    assertSame(hunksAfterAdd[0], hunksAfterRemove[0])
    assertSame(hunks[2], hunksAfterRemove[2])
  }

  @Test
  fun testAddAndRemoveHunkInSection(): Unit = timeoutRunBlocking {
    val file = checker.configure(TWO_SECTION_PATCH)
    val secondSection = readAction { sectionsOf(file)[1] }

    checker.edit(file, readAction { file.text }.indexOf("@@ -5,1"), 0, "@@ -3 +3 @@\n-x\n", Reparse.SECTION)
    readAction {
      assertEquals(4, hunksOf(file).size)
      assertSame(secondSection, sectionsOf(file)[1])
    }

    checker.edit(file, readAction { file.text }.indexOf("@@ -1,2"), "@@ -1,2 +1,2 @@\n a\n-b\n+B\n".length, "", Reparse.SECTION)
    readAction {
      assertEquals(3, hunksOf(file).size)
      assertSame(secondSection, sectionsOf(file)[1])
    }
  }

  @Test
  fun testSplitHunkByTypedHeader(): Unit = timeoutRunBlocking {
    checker.checkEdit(TWO_SECTION_PATCH, "-b", 0, "@@ -2 +2 @@\n", Reparse.SECTION)
  }

  @Test
  fun testJoinHunksByDeletedHeader(): Unit = timeoutRunBlocking {
    // The counts of the first hunk take the lines of the second hunk too.
    val text = TWO_SECTION_PATCH.replace("@@ -1,2 +1,2 @@", "@@ -1,3 +1,3 @@")
    checker.checkEdit(text, "@@ -5,1", 0, "", Reparse.SECTION, deleted = "@@ -5,1 +5,1 @@\n".length)
  }

  /** The counts of the first hunk end it, so the lines of the deleted second hunk leave the section. */
  @Test
  fun testDeletedHeaderLeavesLinesOutsideCountedHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(TWO_SECTION_PATCH, "@@ -5,1", 0, "", Reparse.FULL, deleted = "@@ -5,1 +5,1 @@\n".length)
  }

  /**
   * The new empty line takes a count of the first hunk, so `+B` becomes trailing text. The second hunk follows the text,
   * so the section stays open over it, and the reparse stays in the section.
   */
  @Test
  fun testLineBreakPushesLineOutOfCountedHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(TWO_SECTION_PATCH, " a\n", 2, "\n", Reparse.SECTION)
  }

  @Test
  fun testAddLineToHunkWithoutHeader(): Unit = timeoutRunBlocking {
    checker.checkEdit("diff a.txt\n--- a.txt\n+++ a.txt\n-a\n+b\n", "+b", 0, "+c\n", Reparse.SECTION)
  }

  @Test
  fun testChangeUnifiedHunkToContextHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(TWO_SECTION_PATCH, "@@ -5,1", 0, "***************", Reparse.SECTION, deleted = "@@ -5,1 +5,1 @@".length)
  }

  @Test
  fun testContextHunkTakesRangeLineAfterSection(): Unit = timeoutRunBlocking {
    val text = "diff a.txt\n--- a.txt\n+++ a.txt\n@@ -1 +1 @@\n-a\n+b\n--- 1 ----\n"
    checker.checkEdit(text, "@@ -1 +1 @@", 0, "***************", Reparse.FULL, deleted = "@@ -1 +1 @@".length)
  }

  @Test
  fun testBrokenHunkHeaderLetsTextAfterSectionJoinIt(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "@@ -1,3", 1, "x", Reparse.FULL, deleted = 1)
  }

  @Test
  fun testBrokenDiffLineJoinsSectionBefore(): Unit = timeoutRunBlocking {
    val text = "diff --git a/e.txt b/e.txt\nnew file mode 100644\n" +
               "diff --git a/b.txt b/b.txt\n--- a/b.txt\n+++ b/b.txt\n@@ -1 +1 @@\n-d\n+D\n"
    checker.checkEdit(text, "diff --git a/b.txt", 3, "", Reparse.FULL, deleted = 1)
  }

  @Test
  fun testFileHeaderBecomesRangeLineOfContextHunkBefore(): Unit = timeoutRunBlocking {
    val text = "*** a.txt\n--- a.txt\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\n" +
               "--- c.txt\n+++ c.txt\n@@ -1 +1 @@\n-x\n+y\n"
    checker.checkEdit(text, "--- c.txt", 4, "1 ----", Reparse.FULL, deleted = "c.txt".length)
  }

  /** The `Index: ` line of the second file starts its section only with a file header after it. */
  @Test
  fun testIndexLineLosesSectionWhenFileHeadersGo(): Unit = timeoutRunBlocking {
    checker.checkEdit(INDEX_PATCH, "--- b.txt", 0, "", Reparse.FULL, deleted = "--- b.txt\n+++ b.txt\n".length)
  }

  /** The `Index: ` line of the second file keeps its section, because a file header follows it. */
  @Test
  fun testNewHunkInSectionBeforeIndexLineReparsesSection(): Unit = timeoutRunBlocking {
    checker.checkEdit(INDEX_PATCH, "@@ -3 +3 @@", 0, "@@ -2 +2 @@\n-x\n", Reparse.SECTION)
  }

  /**
   * The `Index: ` line after the header pair and the hunk after it are in the first section, as `PatchReader` keeps the
   * file. A new hunk before the line thus reparses the section.
   */
  @Test
  fun testNewHunkBeforeIndexLineAfterHeaderPairReparsesSection(): Unit = timeoutRunBlocking {
    val text = "Index: a.txt\n===\n--- a.txt\n+++ a.txt\ntext\nIndex: b.txt\n===\n@@ -1 +1 @@\n-x\n+y\n"
    checker.checkEdit(text, "text", 0, "@@ -1 +1 @@", Reparse.SECTION, deleted = "text".length)
  }

  /** The `Index: ` line after the header pair of the first file starts its section only with a file header after it. */
  @Test
  fun testIndexLineAfterHeaderPairLosesSectionWhenFileHeadersGo(): Unit = timeoutRunBlocking {
    checker.checkEdit(HEADER_PAIR_INDEX_PATCH, "--- b.txt", 0, "", Reparse.FULL, deleted = "--- b.txt\n+++ b.txt\n".length)
  }

  /** The `Index: ` line after the header pair of the first file keeps its section, because a file header follows it. */
  @Test
  fun testNewHunkInSectionAfterHeaderPairIndexLineReparsesSection(): Unit = timeoutRunBlocking {
    checker.checkEdit(HEADER_PAIR_INDEX_PATCH, "@@ -1 +1 @@", 0, "@@ -2 +2 @@\n-x\n", Reparse.SECTION)
  }

  /** The new file headers end the first section at its header pair, and the `Index: ` line after them starts the next section. */
  @Test
  fun testNewFileHeadersAfterHeaderPairStartSection(): Unit = timeoutRunBlocking {
    val text = "--- a.txt\n+++ a.txt\ntext\nIndex: b.txt\n===\n--- b.txt\n+++ b.txt\n@@ -1 +1 @@\n-e\n+f\n"
    checker.checkEdit(text, "text", 0, "--- x.txt\n+++ x.txt", Reparse.FULL, deleted = "text".length)
  }

  /** In a context section, a `--- ` header starts no file, so the `Index: ` line before it loses its section. */
  @Test
  fun testIndexLineLosesSectionWhenContextFileStartBecomesUnifiedHeader(): Unit = timeoutRunBlocking {
    checker.checkEdit(CONTEXT_INDEX_PATCH, "*** b.txt", 0, "---", Reparse.FULL, deleted = "***".length)
  }

  /** The check with a document is slow, so each of its samples has its own test. */
  @Test
  fun testBruteForceOfUnifiedSampleGivesTreeOfFreshParse(): Unit = timeoutRunBlocking(10.minutes) {
    val result = checker.bruteForce(listOf(BRUTE_FORCE_SAMPLES[0]), DOCUMENT_BRUTE_FORCE_CHARS)
    result.assertNoProblem()
    assertTrue(result.count(Reparse.HUNK.kind) > 0, "No hunk reparse")
    assertTrue(result.count(Reparse.SECTION.kind) > 0, "No section reparse")
  }

  @Test
  fun testBruteForceOfContextSampleGivesTreeOfFreshParse(): Unit = timeoutRunBlocking(10.minutes) {
    checker.bruteForce(listOf(BRUTE_FORCE_SAMPLES[1]), DOCUMENT_BRUTE_FORCE_CHARS).assertNoProblem()
  }

  /**
   * A document holds no `\r`, so this check edits files without a document. It is also faster than the check with a
   * document, so it takes all samples and more chars.
   */
  @Test
  fun testBruteForceWithoutDocumentGivesTreeOfFreshParse(): Unit = timeoutRunBlocking(5.minutes) {
    val result = checker.bruteForceWithoutDocument(BRUTE_FORCE_SAMPLES, "\n\r @+-*d\\1I")
    result.assertNoProblem()
    assertTrue(result.count(Reparse.HUNK.kind) > 0, "No hunk reparse")
    assertTrue(result.count(Reparse.SECTION.kind) > 0, "No section reparse")
  }
}

/** The chars of the brute-force check with a document. A document holds no `\r`. */
private const val DOCUMENT_BRUTE_FORCE_CHARS = "\n @+-*d"

/** An IDEA patch with an `Index: ` line between two hunks of the first file. */
private const val INDEX_PATCH = "Index: a.txt\n===\n--- a.txt\n+++ a.txt\n@@ -1 +1 @@\n-a\n+b\nIndex: a.txt\n===\n@@ -3 +3 @@\n-c\n+d\n" +
                                "Index: b.txt\n===\n--- b.txt\n+++ b.txt\n@@ -1 +1 @@\n-e\n+f\n"

/** A context patch with an `Index: ` line between its two files. */
private const val CONTEXT_INDEX_PATCH = "*** a.txt\n--- a.txt\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\n" +
                                        "Index: b.txt\n===\n*** b.txt\n--- b.txt\n***************\n*** 1 ****\n! c\n--- 1 ----\n! d\n"

/** A patch with a file without a hunk, and the `Index: ` line of the second file after the header pair of the first. */
private const val HEADER_PAIR_INDEX_PATCH = "--- a.txt\n+++ a.txt\nIndex: b.txt\n===\n--- b.txt\n+++ b.txt\n@@ -1 +1 @@\n-e\n+f\n"

/**
 * The samples of the brute-force checks: hunks in sections, a context diff, a counted hunk with an empty line and a
 * no-newline marker, trailing text between two hunks, `\r\n` line breaks, an IDEA patch, `Index: ` lines between
 * hunks and between files, `Index: ` lines after a header pair, and a `--- ` header and an `Index: ` line after a
 * context hunk.
 */
private val BRUTE_FORCE_SAMPLES = listOf(
  "diff a.txt\n--- a.txt\n+++ a.txt\n@@ -1 +1 @@\n-a\n+b\n@@ -3 +3 @@\n c\n\ndiff b.txt\n",
  "Index: a.txt\n*** a.txt\n--- a.txt\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\ntext\n",
  "diff a\n@@ -1,2 +1,2 @@\n a\n\n\\ No newline at end of file\nt\n",
  "diff a\n@@ -1 +1 @@\n-a\nt\nu\n@@ -3 +3 @@\n+d\n",
  "diff a\r\n--- a\r\n+++ a\r\n@@ -1,2 +1,2 @@\r\n-a\r\n\r\n+b\r\nt\r\n",
  "Index: a.txt\n===\n--- a.txt\n+++ a.txt\n@@ -1 +1 @@\n-a\n@@ -3 +3 @@\n+d\n",
  "--- a\n+++ a\n@@ -1 +1 @@\n-a\nIndex: a\n=\n@@ -3 +3 @@\n+d\nIndex: b\n=\n--- b\n+++ b\n@@ -1 +1 @@\n-e\n",
  "--- a\n+++ a\nIndex: b\n=\n--- b\n+++ b\nIndex: c\n=\n@@ -1 +1 @@\n-e\n",
  "*** a\n--- a\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\n--- x\nIndex: b\n=\n*** b\n--- b\n",
)
