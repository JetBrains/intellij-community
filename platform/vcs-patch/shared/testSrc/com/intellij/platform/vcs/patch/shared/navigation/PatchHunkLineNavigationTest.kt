// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val UNAPPLIED = "a\nb\nc\nd\n"
private const val APPLIED = "a\nB\nX\nc\nd\n"

@TestApplication
class PatchHunkLineNavigationTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  private val project get() = myFixture.project

  private lateinit var file: PsiFile

  @BeforeEach
  fun setUp() {
    file = myFixture.addFileToProject("src/Foo.txt", "")
  }

  @Test
  fun testContextLine() {
    assertLines(patch(" <caret>a\n-b\n+B\n+X\n c"), unapplied = 1, applied = 1)
  }

  @Test
  fun testRemovedLine() {
    assertLines(patch(" a\n-<caret>b\n+B\n+X\n c"), unapplied = 2, applied = 2)
  }

  @Test
  fun testAddedLine() {
    assertLines(patch(" a\n-b\n+<caret>B\n+X\n c"), unapplied = 2, applied = 2)
  }

  @Test
  fun testSecondAddedLine() {
    assertLines(patch(" a\n-b\n+B\n+<caret>X\n c"), unapplied = 3, applied = 3)
  }

  @Test
  fun testContextLineAfterChange() {
    assertLines(patch(" a\n-b\n+B\n+X\n <caret>c"), unapplied = 3, applied = 4)
  }

  @Test
  fun testHunkHeader() {
    assertLines("--- a/src/Foo.txt\n+++ b/src/Foo.txt\n@@ -1,3 +1<caret>,4 @@\n a\n-b\n+B\n+X\n c", unapplied = 1, applied = 1)
  }

  @Test
  fun testNewFile() {
    assertLines("--- /dev/null\n+++ b/src/Foo.txt\n@@ -0,0 +1,2 @@\n+<caret>a\n+b", unapplied = 1, applied = 1)
  }

  @Test
  fun testAnyPlaceInLine() {
    assertLines(patch(" a\n-b\n+B\n<caret>+X\n c"), unapplied = 3, applied = 3)
    assertLines(patch(" a\n-b\n+B\n+X<caret>\n c"), unapplied = 3, applied = 3)
  }

  @Test
  fun testDeletedFile() {
    assertLines("--- a/src/Foo.txt\n+++ /dev/null\n@@ -1,4 +0,0 @@\n-a\n-<caret>b\n-c\n-d", unapplied = 2, applied = 1)
  }

  @Test
  fun testUnappliedRenameTakesBeforePath() {
    setFileText(UNAPPLIED)
    assertEquals(2, lineOf("--- a/src/Foo.txt\n+++ b/src/Renamed.txt\n@@ -1,3 +1,4 @@\n a\n-<caret>b\n+B\n+X\n c"))
  }

  @Test
  fun testFileDoesNotResolve() {
    setFileText(UNAPPLIED)
    assertThat(targets("--- a/src/Missing.txt\n+++ b/src/Missing.txt\n@@ -1,1 +1,1 @@\n-<caret>a\n+b")).isEmpty()
  }

  @Test
  fun testDumbMode() {
    setFileText(UNAPPLIED)
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      assertEquals(3, lineOf(patch(" a\n-b\n+B\n+X\n <caret>c")))
    }
  }

  @Test
  fun testContextHunk() {
    setFileText(UNAPPLIED)
    val patch = "*** src/Foo.txt\n--- src/Foo.txt\n***************\n*** 1,3 ****\n  <caret>a\n! b\n  c\n--- 1,3 ----\n  a\n! B\n  c"
    assertThat(targets(patch)).isEmpty()
  }

  @Test
  fun testTextLine() {
    setFileText(UNAPPLIED)
    assertThat(targets("Some <caret>text\n" + patch(" a\n-b\n+B\n+X\n c"))).isEmpty()
  }

  @Test
  fun testQuotedPathWithEscapes() {
    val escaped = myFixture.addFileToProject("src/\u0444.txt", UNAPPLIED)
    val patch = "--- \"a/src/\\321\\204.txt\"\n+++ \"b/src/\\321\\204.txt\"\n@@ -1,3 +1,4 @@\n a\n-<caret>b\n+B\n+X\n c"
    val target = targets(patch).single()
    runReadActionBlocking {
      assertEquals(escaped.virtualFile, target.containingFile.virtualFile)
      assertEquals(1, escaped.fileDocument.getLineNumber(target.textOffset))
    }
  }

  private fun patch(body: String): String = "--- a/src/Foo.txt\n+++ b/src/Foo.txt\n@@ -1,3 +1,4 @@\n$body"

  private fun assertLines(patch: String, unapplied: Int, applied: Int) {
    setFileText(UNAPPLIED)
    assertEquals(unapplied, lineOf(patch), "unapplied")
    setFileText(APPLIED)
    assertEquals(applied, lineOf(patch), "applied")
  }

  private fun lineOf(patch: String): Int {
    val targets = targets(patch)
    assertThat(targets).hasSize(1)
    val target = targets[0]
    return runReadActionBlocking {
      val targetFile = target.containingFile
      assertEquals("src/Foo.txt", VfsUtilCore.getRelativePath(targetFile.virtualFile, project.guessProjectDir()!!))
      targetFile.fileDocument.getLineNumber(target.textOffset) + 1
    }
  }

  private fun targets(patch: String): Array<PsiElement> {
    myFixture.configureByText("a.patch", patch)
    return runReadActionBlocking { GotoDeclarationAction.findAllTargetElements(project, myFixture.editor, myFixture.caretOffset) }
  }

  private fun setFileText(text: String) {
    WriteCommandAction.runWriteCommandAction(project) {
      file.fileDocument.setText(text)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }
  }
}
