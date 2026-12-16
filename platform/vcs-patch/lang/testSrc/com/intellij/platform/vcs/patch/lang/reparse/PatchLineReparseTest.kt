// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.reparse

import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.PatchTextLine
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** Checks the reparse after an edit inside one line or one run of line breaks. */
@TestApplication
class PatchLineReparseTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private val checker get() = PatchReparseChecker(myFixture)

  @Test
  fun testTypeInAddedLine(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "+B", 1, "x", Reparse.LINE)
  }

  @Test
  fun testTypeInRemovedLine(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "-b", 2, "x", Reparse.LINE)
  }

  @Test
  fun testTypeInContextLine(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "\n a\n", 2, "x", Reparse.LINE)
  }

  @Test
  fun testTypeInChangedLineOfContextHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(CONTEXT_PATCH, "! B", 2, "x", Reparse.LINE)
  }

  @Test
  fun testChangeNumberInHunkHeader(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "@@ -1,3", 4, "4", Reparse.LINE, deleted = 1)
  }

  /** A new count changes the lexer state after the header, so the hunk reparses. */
  @Test
  fun testChangeCountInHunkHeader(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "@@ -1,3", 6, "4", Reparse.HUNK, deleted = 1)
  }

  @Test
  fun testChangeNumberInRangeLineOfContextHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(CONTEXT_PATCH, "--- 1,2 ----", 6, "3", Reparse.LINE, deleted = 1)
  }

  @Test
  fun testTypeInPath(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "--- a/a.txt", 7, "b", Reparse.LINE)
  }

  @Test
  fun testTypeInTextAfterHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "text", 2, "x", Reparse.LINE)
  }

  @Test
  fun testTextLineKeepsItsLeafClass(): Unit = timeoutRunBlocking {
    val file = checker.configure(UNIFIED_PATCH)
    val textLine = { SyntaxTraverser.psiTraverser(file).filter(PatchTextLine::class.java).single { it.text.startsWith("te") } }
    readAction { assertInstanceOf(PatchTextLine::class.java, textLine()) }

    checker.edit(file, UNIFIED_PATCH.indexOf("text") + 2, 0, "x", Reparse.LINE)
    readAction { assertEquals("texxt", textLine().text) }
  }

  @Test
  fun testTypeInDiffstatPath(): Unit = timeoutRunBlocking {
    checker.checkEdit(DIFFSTAT_PATCH, " a.txt |", 2, "b", Reparse.LINE)
  }

  @Test
  fun testDiffstatLineLosesBar(): Unit = timeoutRunBlocking {
    checker.checkEdit(DIFFSTAT_PATCH, " a.txt |", 7, "", Reparse.FULL, deleted = 1)
  }

  @Test
  fun testTextLineGetsDiffstatForm(): Unit = timeoutRunBlocking {
    checker.checkEdit(DIFFSTAT_PATCH, " 1 file changed", 2, " | 3", Reparse.FULL, deleted = " file changed".length)
  }

  @Test
  fun testAddLineBreakBetweenHunkLines(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNCOUNTED_PATCH, "-b", 2, "\n", Reparse.LINE_BREAK)
  }

  /** In a counted hunk, the new empty line takes a count, so `+B` leaves the hunk. */
  @Test
  fun testAddLineBreakInCountedHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "-b", 2, "\n", Reparse.FULL)
  }

  @Test
  fun testChangeFirstCharacterOfHunkLine(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "+B", 0, "-", Reparse.HUNK, deleted = 1)
  }

  @Test
  fun testRemovedLineBecomesFileHeader(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNCOUNTED_PATCH, "-b", 0, "--- ", Reparse.FULL)
  }

  /** In a counted hunk, `--- -b` is a removed line, but the state of [stateAfter] cannot tell it, so the hunk reparses. */
  @Test
  fun testRemovedLineLikeFileHeaderInCountedHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "-b", 0, "--- ", Reparse.HUNK)
  }

  @Test
  fun testRemovedLineBecomesSignatureLine(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNCOUNTED_PATCH, "-b", 1, "- ", Reparse.FULL, deleted = 1)
  }

  @Test
  fun testSignatureLikeRemovedLineInCountedHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "-b", 1, "- ", Reparse.HUNK, deleted = 1)
  }

  @Test
  fun testSignatureLineBecomesRemovedLine(): Unit = timeoutRunBlocking {
    checker.checkEdit("diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n-- \n2.40\n", "-- \n", 3, "x", Reparse.FULL)
  }

  @Test
  fun testRangeLineBecomesHunkSeparator(): Unit = timeoutRunBlocking {
    checker.checkEdit(CONTEXT_PATCH, "*** 1,2 ****", 3, "********", Reparse.FULL, deleted = 5)
  }

  @Test
  fun testBeforeFileHeaderBecomesAfterFileHeader(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "--- a/a.txt", 0, "+++", Reparse.SECTION, deleted = 3)
  }

  @Test
  fun testTextAfterAfterFileHeaderGetsHunkLineStart(): Unit = timeoutRunBlocking {
    checker.checkEdit("--- a.txt\n+++ a.txt\ntext\n@@ -1 +1 @@\n-a\n", "text", 0, "+", Reparse.FULL)
  }

  @Test
  fun testTypeAtEndOfNoNewlineMarkerInCountedHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(NO_NEWLINE_PATCH, "end of file", 11, "x", Reparse.LINE)
  }

  /** The broken marker ends the counted hunk, so the marker and `+b` leave the hunk. */
  @Test
  fun testBreakNoNewlineMarkerInCountedHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(NO_NEWLINE_PATCH, "No newline", 2, "x", Reparse.FULL)
  }

  /** The approximate state of [stateAfter] and the real state of the used-up counted hunk give the line the same token. */
  @Test
  fun testTextAfterUsedUpCountedHunkBecomesSignatureLine(): Unit = timeoutRunBlocking {
    checker.checkEdit(USED_UP_HUNK_PATCH, "x- ", 0, "-", Reparse.LINE, deleted = 1)
  }

  /** In a used-up counted hunk, a no-newline marker joins the hunk, so the text line cannot stay a leaf. */
  @Test
  fun testTextAfterUsedUpCountedHunkBecomesNoNewlineMarker(): Unit = timeoutRunBlocking {
    checker.checkEdit(USED_UP_HUNK_PATCH, "x- ", 0, "\\ No newline at end of file", Reparse.FULL, deleted = 1)
  }

  @Test
  fun testTypeSpaceInEmptyLineOfHunk(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "\n-b", 0, " ", Reparse.HUNK)
  }

  @Test
  fun testTypeEnterInsideLine(): Unit = timeoutRunBlocking {
    checker.checkEdit(UNIFIED_PATCH, "+B", 1, "\n", Reparse.FULL)
  }

  @Test
  fun testLineReparseCopiesTheLineText(): Unit = timeoutRunBlocking {
    val file = checker.configure(UNIFIED_PATCH)
    checker.edit(file, UNIFIED_PATCH.indexOf("+B") + 1, 0, "x", Reparse.LINE)
    readAction {
      val line = SyntaxTraverser.astTraverser(file.node).filter(LeafElement::class.java).single { it.textMatches("+xB") }
      assertInstanceOf(String::class.java, line.chars)
    }
  }

  @Test
  fun testLineBreakReparseCopiesTheLineBreaks(): Unit = timeoutRunBlocking {
    val file = checker.configure(UNCOUNTED_PATCH)
    checker.edit(file, UNCOUNTED_PATCH.indexOf("\n-b"), 0, "\n".repeat(50), Reparse.LINE_BREAK)
    readAction {
      val lineBreaks = SyntaxTraverser.astTraverser(file.node).filter(LeafElement::class.java).single { it.textLength == 52 }
      assertInstanceOf(String::class.java, lineBreaks.chars)
    }
  }

  @Test
  fun testHunkAndPathLineStayAfterLineReparse(): Unit = timeoutRunBlocking {
    val file = checker.configure(UNIFIED_PATCH)
    val hunk = readAction { PsiTreeUtil.findChildOfType(file, PatchHunk::class.java)!! }
    val pathLine = readAction { PsiTreeUtil.findChildrenOfType(file, PatchPathLine::class.java).first { it.text.startsWith("--- ") } }

    checker.edit(file, UNIFIED_PATCH.indexOf("+B") + 1, 0, "x", Reparse.LINE)
    readAction {
      assertSame(hunk, PsiTreeUtil.findChildOfType(file, PatchHunk::class.java)!!)
      assertEquals("+xB", hunk.lastChild.text)
    }

    checker.edit(file, readAction { file.text }.indexOf("--- a/a.txt") + 7, 0, "b", Reparse.LINE)
    readAction {
      assertSame(pathLine, PsiTreeUtil.findChildrenOfType(file, PatchPathLine::class.java).first { it.text.startsWith("--- ") })
      assertEquals("ab.txt", pathLine.paths().single().path)
    }
  }
}

/** A counted hunk with a no-newline marker after its first line. */
private const val NO_NEWLINE_PATCH = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n\\ No newline at end of file\n+b\n"

/** A counted hunk whose counts are used up, and a text line after it. A one-char edit of the text line keeps a part of it. */
private const val USED_UP_HUNK_PATCH = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\nx- \n"
