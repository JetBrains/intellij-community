// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.SyntaxTraverser
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

/**
 * Feeds broken patches to the highlighting, the reference contributors and the path completion.
 * Each one must run without an exception.
 */
@TestApplication
class PatchBackendBrokenInputTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.addFileToProject("a.txt", "a\nb\nc\n")
    myFixture.addFileToProject("dir/b.txt", "d\n")
  }

  @Test
  fun testRandomlyBrokenPatches(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    val random = Random(42)
    repeat(150) {
      val text = mutate(SEEDS.random(random), random)
      try {
        check(text, random)
      }
      catch (e: Throwable) {
        throw AssertionError("Failure on the patch '${text.escaped()}'", e)
      }
    }
  }

  private suspend fun check(text: String, random: Random) {
    myFixture.configureByText("a.patch", text)
    myFixture.doHighlighting()
    readAction {
      for (element in SyntaxTraverser.psiTraverser(myFixture.file)) {
        for (reference in element.references) reference.resolve()
      }
    }
    withContext(Dispatchers.EDT) {
      val length = myFixture.editor.document.textLength
      myFixture.editor.caretModel.moveToOffset(random.nextInt(length + 1))
      myFixture.complete(CompletionType.BASIC)
      myFixture.lookup?.hideLookup(true)
    }
  }

  private fun mutate(seed: String, random: Random): String {
    val text = StringBuilder(seed)
    repeat(random.nextInt(1, 5)) {
      when (random.nextInt(3)) {
        0 -> {
          val start = random.nextInt(text.length + 1)
          text.delete(start, minOf(text.length, start + random.nextInt(1, 20)))
        }
        1 -> text.insert(random.nextInt(text.length + 1), FRAGMENTS.random(random))
        else -> {
          val lines = text.split('\n').toMutableList()
          lines.shuffle(random)
          text.setLength(0)
          text.append(lines.joinToString("\n"))
        }
      }
    }
    return text.toString()
  }
}

private fun String.escaped(): String = replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

private val FRAGMENTS = listOf(
  "@@", "@@ ", "@@ -1", "@@ -1,2 +1,2 @@", "@@ -99999999999 +1 @@", "@@ -2147483647,2 +1 @@", "@@ -1 +2147483647,0 @@",
  "***************", "*** 1,2 ****", "--- 1 ----", "--- ", "+++ ", "+++ /dev/null", "diff --git ", "diff --git \"a/x", "Index: ",
  "\\ No newline at end of file", "\n", "\n\n", " ", "\t", "+", "-", " | ", " a.txt | 2 +-", " .../b.txt | 1 +", " {a => b}/c | 1 +",
  "\"", "a/", "b/", "dir/", "x", "0123456789abcdef", " (revision 0123456789abcdef)", "From 0123456789abcdef0123456789abcdef01234567 Mon",
)

private val SEEDS = listOf(
  "diff --git a/a.txt b/a.txt\nindex 0123456..789abcd 100644\n--- a/a.txt\n+++ b/a.txt\n@@ -1,3 +1,3 @@\n a\n\n-b\n+B\n" +
  "\\ No newline at end of file\ndiff --git a/dir/b.txt b/dir/b.txt\n--- a/dir/b.txt\n+++ b/dir/b.txt\n@@ -1 +1 @@\n-d\n+D\n",
  "From 0123456789abcdef0123456789abcdef01234567 Mon Sep 17 00:00:00 2001\nSubject: [PATCH] Fix 0123456789ab\n---\n" +
  " a.txt | 2 +-\n .../b.txt | 1 +\n 2 files changed\n\ndiff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n" +
  "@@ -1,2 +1,2 @@ fun a()\n a\n-b\n+B\n-- \n2.50.0\n",
  "Index: a.txt\n===================================================================\n--- a/a.txt\t(revision 0123456789abcdef)\n" +
  "+++ b/a.txt\t(date 1700000000000)\n@@ -1,3 +1,4 @@\n a\n-b\n+B\n c\n",
  "--- a.txt\n+++ a.txt\n a\n-b\n+B\n@@\n-c\n+C\n",
)
