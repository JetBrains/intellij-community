// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.vcs.patch.lang.lexer.CONTEXT_HUNK_SEPARATOR
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.lexer.patchTestDataFiles
import com.intellij.platform.vcs.patch.lang.parser.PatchStructureTracker
import com.intellij.platform.vcs.patch.lang.psi.util.PatchHunkPaths
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

/**
 * Checks that [PatchStructure.hunkPathsOf] gives the paths of [PatchStructureTracker] for each hunk.
 * The tracker paths of a hunk are its [PatchStructureTracker.paths] right after the token that opens the hunk.
 * The inputs are the PSI test data files and random patches of typical lines.
 */
@TestApplication
class PatchStructureTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private val LINES = listOf(
      "diff --git a/x.java b/x.java", "diff -r 1 2 c.py", "Index: y.kt", "Index: other.txt",
      "--- a/x.java", "--- /dev/null", "+++ b/z.py", "+++ /dev/null", "*** a/c.txt", "*** 1,3 ****", "--- 1,3 ----",
      "@@ -1,2 +1,2 @@", "@@ -1 +1 @@ fun()", "@@", CONTEXT_HUNK_SEPARATOR,
      " context", "+added", "-removed", "! changed", "\\ No newline at end of file", "", "",
      "some text", "-- ", " x.java | 3 ++-", "From 1234 Mon Sep 17 00:00:00 2001", "Subject: [PATCH] t",
    )
  }

  private val project get() = projectFixture.get()

  @Test
  fun testDataFiles(): Unit = timeoutRunBlocking(1.minutes) {
    for (file in patchTestDataFiles()) {
      assertSamePaths(StringUtil.convertLineSeparators(file.readText()), file.name)
    }
  }

  @Test
  fun testRandomPatches(): Unit = timeoutRunBlocking(2.minutes) {
    for (seed in 0 until 2000) {
      val random = Random(seed)
      val text = List(random.nextInt(1, 30)) { LINES.random(random) }.joinToString("\n")
      assertSamePaths(text, "seed $seed")
    }
  }

  private suspend fun assertSamePaths(text: String, name: String) {
    assertEquals(trackerPaths(text).joinToString("\n"), psiPaths(text).joinToString("\n"), "$name:\n$text")
  }

  /** Returns the [PatchStructureTracker.paths] after each token that opens a hunk, in the text order. */
  private fun trackerPaths(text: String): List<PatchHunkPaths> {
    val lexer = PatchLexer()
    val tracker = PatchStructureTracker()
    val paths = ArrayList<PatchHunkPaths>()
    lexer.start(text, 0, text.length, 0)
    while (true) {
      val type = lexer.tokenType ?: break
      if (tracker.step(type, text, lexer.tokenStart, lexer.tokenEnd).opensHunk) paths.add(tracker.paths)
      lexer.advance()
    }
    return paths
  }

  /** Returns [PatchStructure.hunkPathsOf] for each [PatchHunk] of the parsed [text], in the text order. */
  private suspend fun psiPaths(text: String): List<PatchHunkPaths> = readAction {
    val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, text)
    PsiTreeUtil.findChildrenOfType(file, PatchHunk::class.java).map { PatchStructure.hunkPathsOf(it.firstChild) }
  }
}
