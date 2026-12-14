// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.diff.util.Side
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diff.impl.patch.PatchReader
import com.intellij.openapi.diff.impl.patch.PatchSyntaxException
import com.intellij.openapi.diff.impl.patch.TextFilePatch
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.vcs.changes.patch.tool.PatchViewerHighlighters.createSideBySideViewerHighlighter
import com.intellij.openapi.vcs.changes.patch.tool.PatchViewerHighlighters.createUnifiedViewerHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.viewer.PatchViewerHighlighter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.time.Duration
import kotlin.random.Random

/**
 * Feeds broken patches to [PatchReader] and to the builders and the highlighters of the patch diff viewers.
 * A broken patch must give a [PatchSyntaxException] or patches, never another exception or a hang.
 */
@TestApplication
class PatchReaderBrokenInputTest {
  /** The shortest failing patch for each failure kind, the exception class and its first frame, with the stack trace. */
  private val failures = HashMap<String, String>()

  @Test
  fun truncatedPatches() {
    for (seed in SEEDS) {
      for (length in 0..seed.length) check(seed.substring(0, length))
    }
  }

  @Test
  fun contextHunkWithRangeEndBeforeStart() {
    check("*** a.txt\n--- a.txt\n***************\n*** 5,1 ****\n- c\n--- 4,4 ----\n")
    check("*** a.txt\n--- a.txt\n***************\n*** 4,4 ****\n--- 9,2 ----\n+ c\n")
  }

  @Test
  fun randomlyBrokenPatches() {
    val random = Random(42)
    repeat(4000) { check(mutate(SEEDS.random(random), random)) }
  }

  @AfterEach
  fun reportFailures() {
    if (failures.isEmpty()) return
    fail<Unit>(failures.entries.joinToString("\n") { (kind, text) -> "$kind on '${text.escaped()}'" })
  }

  private fun check(text: String) {
    try {
      assertTimeoutPreemptively(Duration.ofSeconds(10)) { read(text) }
    }
    catch (e: Throwable) {
      val kind = "${e.javaClass.name} at ${e.stackTrace.firstOrNull { !it.className.contains("BrokenInputTest") }}"
      val known = failures[kind]
      if (known == null || known.length > text.length) {
        failures[kind] = text + "\n" + generateSequence(e) { it.cause }.last().stackTrace.take(8).joinToString("\n")
      }
    }
  }

  private fun read(text: String) {
    PatchReader.isPatchContent(text)
    val reader = PatchReader(text)
    try {
      reader.parseAllPatches()
    }
    catch (_: PatchSyntaxException) {
      return
    }
    try {
      reader.getAdditionalInfo(null).compute()
    }
    catch (_: PatchSyntaxException) {
    }
    val scheme = EditorColorsManager.getInstance().globalScheme
    val patches = reader.allPatches.filterIsInstance<TextFilePatch>()
    for (patch in patches) {
      patch.isNewFile
      patch.isDeletedFile
    }
    if (patches.isEmpty()) return
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        for (patch in patches) {
          val state = PatchChangeBuilder().build(patch.hunks)
          highlight(createUnifiedViewerHighlighter(null, scheme, patch, state, this), state.patchContent)
          val sideBySideState = SideBySidePatchChangeBuilder().build(patch.hunks)
          for (side in Side.entries) {
            highlight(createSideBySideViewerHighlighter(null, scheme, patch, sideBySideState, side, this),
                      side.select(sideBySideState.patchContent1, sideBySideState.patchContent2))
          }
        }
      }
    }
  }

  private suspend fun highlight(highlighter: PatchViewerHighlighter, text: CharSequence) {
    highlighter.setText(text)
    highlighter.awaitHighlighting()
  }

  private fun mutate(seed: String, random: Random): String {
    val text = StringBuilder(seed)
    repeat(random.nextInt(1, 5)) {
      when (random.nextInt(4)) {
        0 -> {
          val start = random.nextInt(text.length + 1)
          text.delete(start, minOf(text.length, start + random.nextInt(1, 20)))
        }
        1 -> text.insert(random.nextInt(text.length + 1), FRAGMENTS.random(random))
        2 -> {
          val lines = text.split('\n').toMutableList()
          lines.shuffle(random)
          text.setLength(0)
          text.append(lines.joinToString("\n"))
        }
        else -> {
          val lineStart = text.lastIndexOf("\n", random.nextInt(text.length + 1)) + 1
          text.insert(lineStart, FRAGMENTS.random(random))
        }
      }
    }
    return text.toString()
  }
}

private fun String.escaped(): String = replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")

private val FRAGMENTS = listOf(
  "@@", "@@ ", "@@ -", "@@ -1", "@@ -1,2 +1,2 @@", "@@ -99999999999 +1 @@", "@@ -1,99999999999 +1,0 @@", "@@ -2147483647,2 +1 @@",
  "@@ -0,0 +0,0 @@", "@@ -5,2 +1,1 @@", "***************", "*** ", "*** 1,2 ****", "*** 99999999999,1 ****", "*** 5,1 ****",
  "--- 0,0 ----", "--- ", "--- 1,2 ----", "+++ ", "+++ /dev/null", "--- /dev/null", "diff ", "diff --git ", "diff --git \"a/x",
  "diff --git a/", "diff --git a/a b/b", "new file mode 100644", "deleted file mode 100644", "rename from ", "rename to ",
  "GIT binary patch", "literal 0", "literal 5", "delta 3", "Index: ", "\\", "\\ No newline at end of file", "\r", "\n", "\r\n",
  "\n\n", " ", "  ", "\t", "+", "-", "!", "! ", "+ ", "- ", "\"", "a/", "b/", "x", "<+>", "IDEA additional info:",
  "Subsystem: com.intellij.openapi.diff.impl.patch.BaseRevisionTextPatchEP", "<+>\\u", "<+>\\", "From: ", "Subject: ", "Date: ",
  "From 0123456789abcdef0123456789abcdef01234567 Mon Sep 17 00:00:00 2001",
)

private val SEEDS = listOf(
  "diff --git a/a.txt b/a.txt\nindex 0123456..789abcd 100644\n--- a/a.txt\n+++ b/a.txt\n@@ -1,3 +1,3 @@\n a\n\n-b\n+B\n" +
  "\\ No newline at end of file\ndiff --git a/b.txt b/b.txt\n--- a/b.txt\n+++ b/b.txt\n@@ -1 +1 @@\n-d\n+D\n",
  "From 0123456789abcdef0123456789abcdef01234567 Mon Sep 17 00:00:00 2001\nFrom: A U Thor <a@b.c>\n" +
  "Date: Wed, 26 Aug 2026 18:09:48 +0200\nSubject: [PATCH] Fix\n---\n a.txt | 2 +-\n 1 file changed\n\n" +
  "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1,2 +1,2 @@ fun a()\n a\n-b\n+B\n-- \n2.50.0\n",
  "*** a.txt\n--- a.txt\n***************\n*** 1,2 ****\n  a\n! b\n--- 1,2 ----\n  a\n! B\n***************\n*** 5,5 ****\n- c\n" +
  "--- 4,4 ----\n***************\n*** 7,7 ****\n--- 6,7 ----\n  d\n+ e\n",
  "Index: a.txt\nIDEA additional info:\nSubsystem: com.intellij.openapi.diff.impl.patch.CharsetEP\n<+>UTF-8\n" +
  "===================================================================\ndiff --git a/a.txt b/a.txt\n--- a/a.txt\t(revision 0123456789abcdef)\n" +
  "+++ b/a.txt\t(date 1700000000000)\n@@ -1,3 +1,3 @@\n a\n-b\n+B\n c\n",
  "diff --git a/x.bin b/x.bin\nnew file mode 100644\nindex 0000000..1111111\nGIT binary patch\nliteral 5\nMcmZQzWMXCj0RRIy\n\n" +
  "literal 0\nHcmV?d00001\n\ndiff --git a/c.txt b/d.txt\nsimilarity index 90%\nrename from c.txt\nrename to d.txt\n",
  "--- a.txt\n+++ a.txt\n@@ -1,2 +1,2 @@\r\n a\r\n-b\r\n+B\r\n",
)
