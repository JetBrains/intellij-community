// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.fence

import com.intellij.openapi.util.TextRange
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class PatchFenceFrameTest {
  @Test
  fun frameCoversTheHunkLinesWithoutTheHeaderAndTheLastLineBreak() {
    val text = "--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@\n a\n-b\n+c\n"
    val range = hunkLines(TextRange(text.indexOf("@@"), text.length), text, hasHeader = true)!!
    assertThat(range.substring(text)).isEqualTo(" a\n-b\n+c")
  }

  @Test
  fun crLfLineBreakAtTheEndIsLeftOut() {
    val text = "@@ -1 +1 @@\r\n-a\r\n+b\r\n"
    assertThat(hunkLines(TextRange(0, text.length), text, hasHeader = true)!!.substring(text)).isEqualTo("-a\r\n+b")
  }

  @Test
  fun hunkWithOnlyAHeaderHasNoFrame() {
    assertThat(hunkLines(TextRange(0, 11), "@@ -1 +1 @@", hasHeader = true)).isNull()
    assertThat(hunkLines(TextRange(0, 12), "@@ -1 +1 @@\n", hasHeader = true)).isNull()
  }

  @Test
  fun frameOfAHunkWithoutAHeaderStartsAtItsFirstLine() {
    val text = " a\n-b\n+c\n"
    assertThat(hunkLines(TextRange(0, text.length), text, hasHeader = false)!!.substring(text)).isEqualTo(" a\n-b\n+c")
  }

  @Test
  fun hunkWithoutAHeaderAndWithOneLineHasAFrame() {
    val text = "+new"
    assertThat(hunkLines(TextRange(0, text.length), text, hasHeader = false)!!.substring(text)).isEqualTo("+new")
  }

  @Test
  fun frameHoldsATrailingEmptyLineOfACountedHunk() {
    val text = "@@ -1,2 +1,2 @@\n a\n\n"
    val range = hunkLines(TextRange(0, text.length), text, hasHeader = true, endsWithEmptyLine = true)!!
    assertThat(range).isEqualTo(TextRange(text.indexOf(" a"), text.length - 1))
  }

  @Test
  fun frameOfAHunkWithOnlyAnEmptyLineIsEmptyAtThatLine() {
    val text = "@@ -1 +1 @@\n\n"
    assertThat(hunkLines(TextRange(0, text.length), text, hasHeader = true, endsWithEmptyLine = true)).isEqualTo(TextRange(12, 12))
  }

  @Test
  fun frameHoldsEachTrailingEmptyLineOfACountedHunk() {
    val text = "@@ -1,3 +1,3 @@\n a\n\n\n"
    val range = hunkLines(TextRange(0, text.length), text, hasHeader = true, endsWithEmptyLine = true)!!
    assertThat(range).isEqualTo(TextRange(text.indexOf(" a"), text.length - 1))
  }

  @Test
  fun frameOfAHunkWithOnlyEmptyLinesEndsAtTheLastOne() {
    val text = "@@ -1,2 +1,2 @@\n\n\n"
    assertThat(hunkLines(TextRange(0, text.length), text, hasHeader = true, endsWithEmptyLine = true)).isEqualTo(TextRange(16, 17))
  }

  @Test
  fun frameHoldsATrailingEmptyLineAfterACrLfLineBreak() {
    val text = "@@ -1,2 +1,2 @@\r\n a\r\n\r\n"
    val range = hunkLines(TextRange(0, text.length), text, hasHeader = true, endsWithEmptyLine = true)!!
    assertThat(range).isEqualTo(TextRange(text.indexOf(" a"), text.length - 2))
  }

  @Test
  fun rowRunsJoinLinesOfOneKindAndStopAtAContextLine() {
    val text = "-a\n-b\n c\n+d\n+e\n!f"
    assertThat(runs(text)).containsExactly(
      PatchFenceFrameRenderer.ROWS_REMOVED to "-a\n-b",
      PatchFenceFrameRenderer.ROWS_ADDED to "+d\n+e",
      PatchFenceFrameRenderer.ROWS_CHANGED to "!f",
    )
  }

  @Test
  fun rowRunsSplitAtAChangeOfKind() {
    assertThat(runs("-a\n+b")).containsExactly(PatchFenceFrameRenderer.ROWS_REMOVED to "-a", PatchFenceFrameRenderer.ROWS_ADDED to "+b")
  }

  @Test
  fun rowRunsJoinOverACrLfLineBreak() {
    assertThat(runs("-a\r\n-b")).containsExactly(PatchFenceFrameRenderer.ROWS_REMOVED to "-a\r\n-b")
  }

  /** Splits [text] into hunk line tokens and line break tokens by the first character of each line, as the patch lexer does. */
  private fun runs(text: String): List<Pair<PatchFenceFrameRenderer, String>> {
    val tokens = ArrayList<Pair<IElementType, TextRange>>()
    var start = 0
    while (start < text.length) {
      val lineEnd = text.indexOfAny(charArrayOf('\r', '\n'), start).takeIf { it >= 0 } ?: text.length
      val type = when (text[start]) {
        '-' -> PatchTokenTypes.REMOVED_LINE
        '+' -> PatchTokenTypes.ADDED_LINE
        '!' -> PatchTokenTypes.CHANGED_LINE
        else -> PatchTokenTypes.CONTEXT_LINE
      }
      tokens += type to TextRange(start, lineEnd)
      val breakEnd = if (text.startsWith("\r\n", lineEnd)) lineEnd + 2 else minOf(lineEnd + 1, text.length)
      if (breakEnd > lineEnd) tokens += TokenType.WHITE_SPACE to TextRange(lineEnd, breakEnd)
      start = breakEnd
    }
    return rowRuns(tokens.asSequence(), text).map { (renderer, range) -> renderer to range.substring(text) }
  }
}
