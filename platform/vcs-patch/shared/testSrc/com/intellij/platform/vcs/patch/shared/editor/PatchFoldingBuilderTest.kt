// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class PatchFoldingBuilderTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun testPlaceholdersShowPathsAndHeaders() {
    assertFolding(
      "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n@@ -5 +5,2 @@ fun f()\n c\n+d\n" +
      "diff --git a/b.txt b/c.txt\n--- a/b.txt\n+++ b/c.txt\n@@ -1 +1 @@\n-x\n+y\n",
      "<fold text='a.txt'>diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n" +
      "<fold text='@@ -1 +1 @@'>@@ -1 +1 @@\n-a\n+b</fold>\n" +
      "<fold text='@@ -5 +5,2 @@ fun f()'>@@ -5 +5,2 @@ fun f()\n c\n+d</fold></fold>\n" +
      "<fold text='c.txt'>diff --git a/b.txt b/c.txt\n--- a/b.txt\n+++ b/c.txt\n" +
      "<fold text='@@ -1 +1 @@'>@@ -1 +1 @@\n-x\n+y</fold></fold>\n",
    )
  }

  @Test
  fun testContextHunk() {
    assertFolding(
      "*** a.txt\n--- a.txt\n***************\n*** 1,2 ****\n! a\n  b\n--- 1,3 ----\n! c\n+ d\n  b\n",
      "<fold text='a.txt'>*** a.txt\n--- a.txt\n" +
      "<fold text='***************'>***************\n*** 1,2 ****\n! a\n  b\n--- 1,3 ----\n! c\n+ d\n  b</fold></fold>\n",
    )
  }

  @Test
  fun testSectionWithoutHunkShowsPath() {
    assertFolding(
      "diff --git a/a.png b/a.png\nindex 1..2 100644\nBinary files a/a.png and b/a.png differ\n",
      "<fold text='a.png'>diff --git a/a.png b/a.png\nindex 1..2 100644\nBinary files a/a.png and b/a.png differ</fold>\n",
    )
  }

  @Test
  fun testNewFileSectionShowsPathOfLaterHeader() {
    assertFolding(
      "--- /dev/null\n+++ b/a.txt\n@@ -0,0 +1 @@\n+a\n",
      "<fold text='a.txt'>--- /dev/null\n+++ b/a.txt\n" +
      "<fold text='@@ -0,0 +1 @@'>@@ -0,0 +1 @@\n+a</fold></fold>\n",
    )
  }

  @Test
  fun testMailPrefaceAndTrailerHaveNoRegion() {
    assertFolding(
      "Subject: [PATCH] Fix\n\nBody.\n---\n a.txt | 2 +-\n\n" +
      "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n-- \n2.40.0\n",
      "Subject: [PATCH] Fix\n\nBody.\n---\n a.txt | 2 +-\n\n" +
      "<fold text='a.txt'>diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n" +
      "<fold text='@@ -1 +1 @@'>@@ -1 +1 @@\n-a\n+b</fold></fold>\n" +
      "-- \n2.40.0\n",
    )
  }

  @Test
  fun testDiffstatRunKeepsSummaryLineVisible() {
    assertFolding(
      "Subject: [PATCH] Fix\n---\n a.txt | 2 +-\n .../b.txt | 4 ++--\n c.png | Bin 0 -> 12 bytes\n 3 files changed\n\n" +
      " d.txt | 1 +\n\n e.txt | 1 +\n f.txt | 1 -\n",
      "Subject: [PATCH] Fix\n---\n<fold text='3 files'> a.txt | 2 +-\n .../b.txt | 4 ++--\n c.png | Bin 0 -> 12 bytes</fold>\n" +
      " 3 files changed\n\n d.txt | 1 +\n\n<fold text='2 files'> e.txt | 1 +\n f.txt | 1 -</fold>\n",
    )
  }

  @Test
  fun testOneLineElementsHaveNoRegion() {
    assertFolding(
      "diff --git a/a.txt b/a.txt\n" +
      "Index: b.txt\n--- b.txt\n+++ b.txt\n@@ -0,0 +0,0 @@\n",
      "diff --git a/a.txt b/a.txt\n" +
      "<fold text='b.txt'>Index: b.txt\n--- b.txt\n+++ b.txt\n@@ -0,0 +0,0 @@</fold>\n",
    )
  }

  @Test
  fun testHunkOutsideFileSection() {
    assertFolding(
      "-a\n+b\n",
      "<fold text='...'>-a\n+b</fold>\n",
    )
  }

  private fun assertFolding(text: String, expected: String) {
    myFixture.configureByText("a.patch", text)
    assertEquals(expected, (myFixture as CodeInsightTestFixtureImpl).getFoldingDescription(false, false))
  }
}
