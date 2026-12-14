// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test

/** Checks the [PatchFile] tree of the patch formats: a `git format-patch` mail, an IDEA patch, a plain and a context diff. */
@TestApplication
class PatchFileFormatsTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private val project get() = myFixture.project

  @Test
  fun testFormatPatchMailWithPrefaceAndTrailer(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "From 1234 Mon Sep 17 00:00:00 2001\nFrom: A <a@b.c>\nSubject: [PATCH] Fix\n\nBody.\n---\n a.txt | 2 +-\n 1 file changed\n\n" +
      "diff --git a/a.txt b/a.txt\nindex 1..2 100644\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n-- \n2.40.0\n",
      """
      |PatchFile
      |  PsiElement(TEXT)('From 1234 Mon Sep 17 00:00:00 2001')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('From: A <a@b.c>')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('Subject: [PATCH] Fix')
      |  PsiWhiteSpace('\n\n')
      |  PsiElement(TEXT)('Body.')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('---')
      |  PsiWhiteSpace('\n')
      |  PatchPathLine(PATH_LINE)
      |    PsiElement(TEXT)(' a.txt | 2 +-')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)(' 1 file changed')
      |  PsiWhiteSpace('\n\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/a.txt b/a.txt')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('index 1..2 100644')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a/a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ b/a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-a')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('-- ')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('2.40.0')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testMailSeriesInOneFile(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "From 1 Mon Sep 17 00:00:00 2001\nSubject: [PATCH 1/2] One\n---\n" +
      "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n-- \n2.40.0\n\n" +
      "From 2 Mon Sep 17 00:00:00 2001\nSubject: [PATCH 2/2] Two\n---\n" +
      "diff --git a/b.txt b/b.txt\n--- a/b.txt\n+++ b/b.txt\n@@ -1 +1 @@\n-c\n+d\n-- \n2.40.0\n",
      """
      |PatchFile
      |  PsiElement(TEXT)('From 1 Mon Sep 17 00:00:00 2001')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('Subject: [PATCH 1/2] One')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('---')
      |  PsiWhiteSpace('\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/a.txt b/a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a/a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ b/a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-a')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('-- ')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('2.40.0')
      |  PsiWhiteSpace('\n\n')
      |  PsiElement(TEXT)('From 2 Mon Sep 17 00:00:00 2001')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('Subject: [PATCH 2/2] Two')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('---')
      |  PsiWhiteSpace('\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/b.txt b/b.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a/b.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ b/b.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-c')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+d')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('-- ')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('2.40.0')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testIdeaPatchWithIndexAndSeparatorLines(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "Subject: [PATCH] Change\n---\nIndex: a.txt\nIDEA additional info:\nSubsystem: com.intellij.openapi.diff.impl.patch.CharsetEP\n" +
      "<+>UTF-8\n===================================================================\ndiff --git a/a.txt b/a.txt\n" +
      "--- a/a.txt\t(revision 1)\n+++ b/a.txt\t(date 1)\n@@ -1 +1 @@\n-a\n+b\n" +
      "Index: b.txt\n===================================================================\n--- b.txt\t(revision 1)\n+++ b.txt\t(date 1)\n" +
      "@@ -1 +1 @@\n-c\n+d\n",
      """
      |PatchFile
      |  PsiElement(TEXT)('Subject: [PATCH] Change')
      |  PsiWhiteSpace('\n')
      |  PsiElement(TEXT)('---')
      |  PsiWhiteSpace('\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(INDEX_LINE)('Index: a.txt')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('IDEA additional info:')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('Subsystem: com.intellij.openapi.diff.impl.patch.CharsetEP')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('<+>UTF-8')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('===================================================================')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/a.txt b/a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a/a.txt\t(revision 1)')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ b/a.txt\t(date 1)')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-a')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(INDEX_LINE)('Index: b.txt')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('===================================================================')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- b.txt\t(revision 1)')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ b.txt\t(date 1)')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-c')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+d')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testPlainUnifiedDiffWithoutDiffLine(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "--- a.txt\t2026-01-01\n+++ a.txt\t2026-01-02\n@@ -1 +1 @@\n-a\n+b\n--- b.txt\n+++ b.txt\n@@ -1 +1 @@\n-c\n+d\n",
      """
      |PatchFile
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a.txt\t2026-01-01')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ a.txt\t2026-01-02')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-a')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+b')
      |  PsiWhiteSpace('\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- b.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ b.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-c')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+d')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testContextDiffSection(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "*** a.txt\n--- a.txt\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\n",
      """
      |PatchFile
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('*** a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('***************')
      |      PsiWhiteSpace('\n')
      |      PsiElement(HUNK_HEADER)('*** 1 ****')
      |      PsiWhiteSpace('\n')
      |      PsiElement(CHANGED_LINE)('! a')
      |      PsiWhiteSpace('\n')
      |      PsiElement(HUNK_HEADER)('--- 1 ----')
      |      PsiWhiteSpace('\n')
      |      PsiElement(CHANGED_LINE)('! b')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testNewFileAndDeletedFile(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "diff --git a/new.txt b/new.txt\nnew file mode 100644\nindex 0000000..1\n--- /dev/null\n+++ b/new.txt\n@@ -0,0 +1 @@\n+a\n" +
      "diff --git a/old.txt b/old.txt\ndeleted file mode 100644\nindex 1..0000000\n--- a/old.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-b\n",
      """
      |PatchFile
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/new.txt b/new.txt')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('new file mode 100644')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('index 0000000..1')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- /dev/null')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ b/new.txt')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -0,0 +1 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(ADDED_LINE)('+a')
      |  PsiWhiteSpace('\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/old.txt b/old.txt')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('deleted file mode 100644')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('index 1..0000000')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('--- a/old.txt')
      |    PsiWhiteSpace('\n')
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(FILE_HEADER)('+++ /dev/null')
      |    PsiWhiteSpace('\n')
      |    PatchHunk(HUNK)
      |      PsiElement(HUNK_HEADER)('@@ -1 +0,0 @@')
      |      PsiWhiteSpace('\n')
      |      PsiElement(REMOVED_LINE)('-b')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }

  @Test
  fun testBinaryPatchWithoutHunk(): Unit = timeoutRunBlocking {
    assertPatchTree(
      project,
      "diff --git a/a.png b/a.png\nindex 1..2 100644\nBinary files a/a.png and b/a.png differ\n" +
      "diff --git a/b.png b/b.png\nnew file mode 100644\nindex 0000000..3\nGIT binary patch\nliteral 4\nLcmZQzWMO0g\n\nliteral 0\nHcmV?d00001\n",
      """
      |PatchFile
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/a.png b/a.png')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('index 1..2 100644')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('Binary files a/a.png and b/a.png differ')
      |  PsiWhiteSpace('\n')
      |  PatchFileSection(FILE_SECTION)
      |    PatchPathLine(PATH_LINE)
      |      PsiElement(COMMAND)('diff --git a/b.png b/b.png')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('new file mode 100644')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('index 0000000..3')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('GIT binary patch')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('literal 4')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('LcmZQzWMO0g')
      |    PsiWhiteSpace('\n\n')
      |    PsiElement(TEXT)('literal 0')
      |    PsiWhiteSpace('\n')
      |    PsiElement(TEXT)('HcmV?d00001')
      |  PsiWhiteSpace('\n')
      |""".trimMargin(),
    )
  }
}
