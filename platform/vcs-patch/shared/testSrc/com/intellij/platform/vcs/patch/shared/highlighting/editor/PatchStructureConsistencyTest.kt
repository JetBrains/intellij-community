// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.LanguageHighlighters
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceListBuilder
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.codeFileName
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.CONTEXT_HUNK_SEPARATOR
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.TokenType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

/**
 * Checks that the [StructureWalker] of the editor highlighter and the PSI tree of [PatchHunk]s see the same hunks.
 *
 * A part of a PSI hunk is a run of hunk lines between two hunk header lines of the hunk.
 * Each part must match one body segment of the walker: the same lines, the same format, and the same file name.
 * Both sides drop the line breaks at the ends of a part, because an empty line of a counted hunk is a hunk line.
 * The file name of a PSI hunk comes from [PatchStructure.hunkPathsOf].
 * The inputs are the PSI test data files and random patches of typical lines.
 */
@TestApplication
class PatchStructureConsistencyTest {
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
  fun testDataFiles() {
    val files = File(PlatformTestUtil.getCommunityPath(), PATCH_TEST_DATA).listFiles { it.name.endsWith(".patch") }!!
    for (file in files.sortedBy { it.name }) {
      assertSameParts(StringUtil.convertLineSeparators(file.readText()), file.name)
    }
  }

  @Test
  fun randomPatches() {
    for (seed in 0 until 3000) {
      val random = Random(seed)
      val text = List(random.nextInt(1, 30)) { LINES.random(random) }.joinToString("\n")
      assertSameParts(text, "seed $seed")
    }
  }

  private fun assertSameParts(text: String, name: String) {
    assertEquals(psiParts(text).joinToString("\n"), walkerParts(text).joinToString("\n"), "$name:\n$text")
  }

  private data class Part(val start: Int, val end: Int, val unified: Boolean, val fileName: String?) {
    override fun toString() = "[$start, $end) unified=$unified file=$fileName"
  }

  private fun psiParts(text: String): List<Part> = timeoutRunBlocking(1.minutes) {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, text)
      val parts = ArrayList<Part>()
      for (hunk in PsiTreeUtil.findChildrenOfType(file, PatchHunk::class.java)) {
        val first = hunk.firstChild
        val unified = !first.text.startsWith(CONTEXT_HUNK_SEPARATOR)
        val fileName = codeFileName(PatchStructure.hunkPathsOf(first).path)
        var start = -1
        var end = -1
        fun flush() {
          if (start >= 0) trimmedPart(text, start, end, unified, fileName)?.let(parts::add)
          start = -1
        }
        for (child in generateSequence(first) { it.nextSibling }) {
          when (child.node.elementType) {
            PatchTokenTypes.HUNK_HEADER -> flush()
            TokenType.WHITE_SPACE -> {}
            else -> {
              if (start < 0) start = child.textRange.startOffset
              end = child.textRange.endOffset
            }
          }
        }
        flush()
      }
      parts
    }
  }

  private fun walkerParts(text: String): List<Part> = timeoutRunBlocking(1.minutes) {
    readAction {
      val scheme = EditorColorsManager.getInstance().globalScheme
      val sectionLexer = SectionLexer(LanguageHighlighters(null, scheme))
      val walker = StructureWalker(text, PieceListBuilder(scheme), "", OldBodiesByKey(emptyList()), true, false, sectionLexer)
      walker.walk(0, WalkerState.INITIAL, null)
      walker.segments.mapNotNull { segment ->
        val key = segment.key ?: return@mapNotNull null
        trimmedPart(text, segment.start, segment.start + key.length, key.unified, key.fileName)
      }
    }
  }

  /** Returns the part of `[start, end)` without the line breaks at its ends, or null when only line breaks are left. */
  private fun trimmedPart(text: String, start: Int, end: Int, unified: Boolean, fileName: String?): Part? {
    var from = start
    var to = end
    while (from < to && StringUtil.isLineBreak(text[from])) from++
    while (to > from && StringUtil.isLineBreak(text[to - 1])) to--
    return if (from == to) null else Part(from, to, unified, fileName)
  }
}

private const val PATCH_TEST_DATA: String = "platform/vcs-patch/lang/testData/psi"
