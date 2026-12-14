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

    checker.edit(file, readAction { file.text }.indexOf("+B") + 1, 0, "\n", Reparse.FULL)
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
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, TWO_SECTION_PATCH, 0, false, false) as PsiFileImpl
      val hunk = unparsedHunks(file)[neighbor] as LazyParseableElement
      assertFalse(hunk.isParsed, "The hunk $neighbor is parsed before the edit")
      val offset = file.text.indexOf(anchor) + shift
      val newText = StringBuilder(file.text).replace(offset, offset + 1, "7").toString()
      val range = ChangedPsiRangeUtil.getChangedPsiRange(file, file.treeElement!!, newText)!!
      val reparsed = BlockSupportImpl.reparseIncrementally(file, file.node, range, newText)?.oldNode
      assertInstanceOf(LeafElement::class.java, reparsed)
      assertFalse(hunk.isParsed, "The line reparse lexes the hunk $neighbor")
    }
  }

  @Test
  fun testAddAndRemoveLineInsideHunk(): Unit = timeoutRunBlocking {
    val file = checker.configure(TWO_SECTION_PATCH)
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
    checker.checkEdit(TWO_SECTION_PATCH, "@@ -5,1", 0, "", Reparse.SECTION, deleted = "@@ -5,1 +5,1 @@\n".length)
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

  @Test
  fun testBruteForceGivesTreeOfFreshParse(): Unit = timeoutRunBlocking(5.minutes) {
    val samples = listOf(
      "diff a.txt\n--- a.txt\n+++ a.txt\n@@ -1 +1 @@\n-a\n+b\n@@ -3 +3 @@\n c\n\ndiff b.txt\n",
      "Index: a.txt\n*** a.txt\n--- a.txt\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\ntext\n",
    )
    val result = checker.bruteForce(samples, "\n @+-*d")
    result.assertNoProblem()
    assertTrue(result.count(Reparse.HUNK.kind) > 0, "No hunk reparse")
    assertTrue(result.count(Reparse.SECTION.kind) > 0, "No section reparse")
  }
}
