// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.application.readAction
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.platform.vcs.patch.lang.PatchLanguage
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.util.PatchHunkPaths
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.impl.DebugUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

@TestApplication
class PatchFileTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private val project get() = myFixture.project

  @Test
  fun testPsiTree(): Unit = timeoutRunBlocking {
    val file = myFixture.configureByText("a.patch", "--- a.txt\n+++ a.txt\n@@ -1 +1 @@\n-a\n+b\n")

    assertInstanceOf(PatchFile::class.java, file)
    assertEquals(PatchFileType.INSTANCE, file.fileType)
    assertEquals(PatchLanguage, file.language)
    assertEquals(
      """
      |PatchFile
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-a')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |""".trimMargin().trim(),
      readAction { DebugUtil.psiToString(file, true) }.trim(),
    )
  }

  @Test
  fun testUnifiedHunkWithEmptyLines(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "@@ -1,3 +1,3 @@\n a\n\n-b\n+B\n\n\ntext\n",
      """
      |PatchFile
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('@@ -1,3 +1,3 @@')
      |    PsiWhiteSpace('\n')
      |    PsiElement(CONTEXT_LINE)(' a')
      |    PsiWhiteSpace('\n')
      |    PsiElement(CONTEXT_LINE)('\n')
      |    PsiElement(REMOVED_LINE)('-b')
      |    PsiWhiteSpace('\n')
      |    PsiElement(ADDED_LINE)('+B')
      |  PsiWhiteSpace('\n\n\n')
      |  PsiElement(TEXT)('text')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testAdjacentHunks(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "@@ -1 +1 @@\n-a\n+b\n\n@@ -5 +5 @@\n-e\n",
      """
      |PatchFile
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |    PsiWhiteSpace('\n')
      |    PsiElement(REMOVED_LINE)('-a')
      |    PsiWhiteSpace('\n')
      |    PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n\n')
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('@@ -5 +5 @@')
      |    PsiWhiteSpace('\n')
      |    PsiElement(REMOVED_LINE)('-e')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testContextHunkKeepsRangeLines(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "***************\n*** 1,2 ****\n! a\n  b\n--- 1,2 ----\n! A\n  b\n***************\n*** 5 ****\n- e\n",
      """
      |PatchFile
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('***************')
      |    PsiWhiteSpace('\n')
      |    PsiElement(HUNK_HEADER)('*** 1,2 ****')
      |    PsiWhiteSpace('\n')
      |    PsiElement(CHANGED_LINE)('! a')
      |    PsiWhiteSpace('\n')
      |    PsiElement(CONTEXT_LINE)('  b')
      |    PsiWhiteSpace('\n')
      |    PsiElement(HUNK_HEADER)('--- 1,2 ----')
      |    PsiWhiteSpace('\n')
      |    PsiElement(CHANGED_LINE)('! A')
      |    PsiWhiteSpace('\n')
      |    PsiElement(CONTEXT_LINE)('  b')
      |  PsiWhiteSpace('\n')
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('***************')
      |    PsiWhiteSpace('\n')
      |    PsiElement(HUNK_HEADER)('*** 5 ****')
      |    PsiWhiteSpace('\n')
      |    PsiElement(REMOVED_LINE)('- e')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testBareHunkHeader(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "@@\n-a\n+b\n@@\n c\n",
      """
      |PatchFile
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('@@')
      |    PsiWhiteSpace('\n')
      |    PsiElement(REMOVED_LINE)('-a')
      |    PsiWhiteSpace('\n')
      |    PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('@@')
      |    PsiWhiteSpace('\n')
      |    PsiElement(CONTEXT_LINE)(' c')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testHunkWithoutHeaderAfterFileHeader(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "--- a.txt\n+++ a.txt\n-a\n+b\n",
      """
      |PatchFile
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(REMOVED_LINE)('-a')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testHunkLineAtTextStart(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "-a\n+b\ntext",
      """
      |PatchFile
      |  PatchHunk(HUNK)
      |    PsiElement(REMOVED_LINE)('-a')
      |    PsiWhiteSpace('\n')
      |    PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('text')
      |""".trimMargin(),
    )
  }

  @Test
  fun testCrLfLineBreaks(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "+++ a.txt\r\n@@ -1,2 +1,2 @@\r\n-a\r\n\r\n+b\r\n\r\n",
      """
      |PatchFile
      |  PatchPathLine(PATH_LINE)
      |    PsiElement(FILE_HEADER)('+++ a.txt')
      |  PsiWhiteSpace('\r\n')
      |  PatchHunk(HUNK)
      |    PsiElement(HUNK_HEADER)('@@ -1,2 +1,2 @@')
      |    PsiWhiteSpace('\r\n')
      |    PsiElement(REMOVED_LINE)('-a')
      |    PsiWhiteSpace('\r\n')
      |    PsiElement(CONTEXT_LINE)('\r\n')
      |    PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\r\n\r\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testHunkPathsStayInTheirFileSection(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText(
        "a.patch", PatchFileType.INSTANCE,
        "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n" +
        "diff --git a/e.txt b/e.txt\n--- /dev/null\n+++ /dev/null\n@@ -1 +1 @@\n-c\n",
      )
      val headers = SyntaxTraverser.psiTraverser(file).filter { it.node.elementType == PatchTokenTypes.HUNK_HEADER }.toList()
      assertEquals(PatchHunkPaths("a.txt", "a.txt", false), PatchStructure.hunkPathsOf(headers[0]))
      assertEquals(PatchHunkPaths.NONE, PatchStructure.hunkPathsOf(headers[1]))
    }
  }

  /** `PatchReader` skips the lines between two hunks of a file, so a `+++ ` line there changes no path. */
  @Test
  fun testPathLineAfterHunkChangesNoPath(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText(
        "a.patch", PatchFileType.INSTANCE,
        "--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n+++ b/z.txt\n@@ -5 +5 @@\n-c\n+d\n",
      )
      val headers = SyntaxTraverser.psiTraverser(file).filter { it.node.elementType == PatchTokenTypes.HUNK_HEADER }.toList()
      assertEquals(PatchHunkPaths("a.txt", "a.txt", false), PatchStructure.hunkPathsOf(headers[1]))
    }
  }

  /** `PatchReader` skips an `Index: ` line between two hunks of a file, so the second hunk keeps the paths of the file. */
  @Test
  fun testFileHeaderAfterHeaderPairChangesNoPath(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText(
        "a.patch", PatchFileType.INSTANCE,
        "--- a/a.txt\n+++ b/a.txt\n+++ x.txt\n@@ -1 +1 @@\n-a\n+b\n",
      )
      val headers = SyntaxTraverser.psiTraverser(file).filter { it.node.elementType == PatchTokenTypes.HUNK_HEADER }.toList()
      assertEquals(1, headers.size)
      assertEquals(PatchHunkPaths("a.txt", "a.txt", false), PatchStructure.hunkPathsOf(headers[0]))
    }
  }

  @Test
  fun testHunkAfterIndexLineKeepsPathsOfHeaderPair(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText(
        "a.patch", PatchFileType.INSTANCE,
        "--- a/a.txt\n+++ b/a.txt\nIndex: z.txt\n===\n@@ -1 +1 @@\n-a\n+b\n",
      )
      val headers = SyntaxTraverser.psiTraverser(file).filter { it.node.elementType == PatchTokenTypes.HUNK_HEADER }.toList()
      assertEquals(1, headers.size)
      assertEquals(PatchHunkPaths("a.txt", "a.txt", false), PatchStructure.hunkPathsOf(headers[0]))
    }
  }

  @Test
  fun testHunkAfterIndexLineKeepsPathsOfSection(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText(
        "a.patch", PatchFileType.INSTANCE,
        "--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\nIndex: z.txt\n===\n@@ -5 +5 @@\n-c\n+d\n",
      )
      val headers = SyntaxTraverser.psiTraverser(file).filter { it.node.elementType == PatchTokenTypes.HUNK_HEADER }.toList()
      assertEquals(2, headers.size)
      assertEquals(PatchHunkPaths("a.txt", "a.txt", false), PatchStructure.hunkPathsOf(headers[1]))
    }
  }

  @Test
  fun testHunkPathsOfContextDiff(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText(
        "a.patch", PatchFileType.INSTANCE,
        "*** a/old.c\n--- b/new.c\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\n",
      )
      val header = SyntaxTraverser.psiTraverser(file).first { it.node.elementType == PatchTokenTypes.HUNK_HEADER }
      assertEquals(PatchHunkPaths("old.c", "b/new.c", false), PatchStructure.hunkPathsOf(header))
      assertEquals("b/new.c", PatchStructure.hunkPathsOf(header).path)
    }
  }
}
