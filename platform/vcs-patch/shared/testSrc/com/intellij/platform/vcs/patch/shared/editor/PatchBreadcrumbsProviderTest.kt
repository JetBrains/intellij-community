// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.codeInsight.breadcrumbs.FileBreadcrumbsCollector
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.breadcrumbs.BreadcrumbsProvider
import com.intellij.xml.breadcrumbs.PsiFileBreadcrumbsCollector
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

@TestApplication
class PatchBreadcrumbsProviderTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private val text = "Subject: [PATCH] Fix\n---\n a.txt | 2 +-\n\n" +
                     "diff --git a/dir/a.txt b/dir/a.txt\n--- a/dir/a.txt\n+++ b/dir/a.txt\n@@ -1,2 +1,2 @@ fun a()\n x\n-a\n+b\n" +
                     "diff --git a/b.txt b/b.txt\ndeleted file mode 100644\n--- a/b.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-y\n"

  @Test
  fun testHunkLineHasSectionAndHunkStickyLines(): Unit = timeoutRunBlocking {
    val file = myFixture.configureByText("a.patch", text).virtualFile
    readAction {
      val collector = FileBreadcrumbsCollector.findBreadcrumbsCollector(myFixture.project, file)
      val document = myFixture.editor.document
      val infos = collector.computeStickyLineInfos(file, document, document.getLineEndOffset(document.getLineNumber(text.indexOf("+b"))))
      assertEquals(listOf(text.indexOf("@@ -1,2"), text.indexOf("diff --git a/dir")), infos.map { it.textOffset })
      val sectionEnd = text.indexOf("\ndiff --git a/b.txt")
      assertEquals(listOf(sectionEnd, sectionEnd), infos.map { it.endOffset })
    }
  }

  @Test
  fun testStickyLinesAreTheLinesOfThePsiCollector(): Unit = timeoutRunBlocking {
    val patch = "@@ -1 +1 @@\n-top\n+top  \n\n" + text + "\n\n" + " c.txt\t\n" +
                "*** c.txt\n--- c.txt\n***************\n*** 1 ****\n! c\n--- 1 ----\n! d\n\n\ntext after\n"
    val file = myFixture.configureByText("a.patch", patch).virtualFile
    readAction {
      val collector = FileBreadcrumbsCollector.findBreadcrumbsCollector(myFixture.project, file)
      assertInstanceOf(PatchBreadcrumbsCollector::class.java, collector)
      val psiCollector = PsiFileBreadcrumbsCollector(myFixture.project)
      val document = myFixture.editor.document
      for (offset in 0..document.textLength) {
        assertEquals(psiCollector.computeStickyLineInfos(file, document, offset), collector.computeStickyLineInfos(file, document, offset), "offset $offset")
      }
    }
  }

  @Test
  fun testPrefaceLineHasNoStickyLine(): Unit = timeoutRunBlocking {
    val file = myFixture.configureByText("a.patch", text).virtualFile
    readAction {
      val collector = FileBreadcrumbsCollector.findBreadcrumbsCollector(myFixture.project, file)
      assertThat(collector.computeStickyLineInfos(file, myFixture.editor.document, text.indexOf("\n"))).isEmpty()
    }
  }

  @Test
  fun testCrumbTexts(): Unit = timeoutRunBlocking {
    val psiFile = myFixture.configureByText("a.patch", text + "*** c.txt\n--- c.txt\n***************\n*** 1 ****\n! c\n--- 1 ----\n! d\n")
    readAction {
      val provider = BreadcrumbsProvider.EP_NAME.extensionList.first { it is PatchBreadcrumbsProvider }
      val sections = PsiTreeUtil.findChildrenOfType(psiFile, PatchFileSection::class.java).toList()
      assertEquals(listOf("a.txt", "b.txt", "c.txt"), sections.map { provider.getElementInfo(it) })
      assertEquals("dir/a.txt", provider.getElementTooltip(sections.first()))
      val hunks = PsiTreeUtil.findChildrenOfType(psiFile, PatchHunk::class.java).toList()
      assertEquals(listOf("@@ -1,2 +1,2 @@ fun a()", "@@ -1 +0,0 @@", "*** 1 ****"), hunks.map { provider.getElementInfo(it) })
    }
  }
}
