// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.toTextRange
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.tree.TokenSet

/**
 * The numbers of a unified hunk header `@@ -a,b +c,d @@`.
 * The starts are 1-based as written. An omitted count is 1.
 * [numbersRange] covers `-a,b +c,d` and is relative to the start of the line.
 *
 * The counted hunks of [com.intellij.platform.vcs.patch.lang.lexer.PatchLexer] use this parser.
 */
internal class PatchHunkHeader(
  val beforeStart: Int,
  val beforeCount: Int,
  val afterStart: Int,
  val afterCount: Int,
  val numbersRange: TextRange,
) {
  companion object {
    /** The same pattern as `PatchReader.ourUnifiedHunkStartPattern`. */
    private val UNIFIED_HUNK_START = Regex("""@@ -(\d+)(,(\d+))? \+(\d+)(,(\d+))? @@.*""")

    /** The token types of the lines of a unified hunk body. */
    val HUNK_LINES: TokenSet = TokenSet.create(PatchTokenTypes.CONTEXT_LINE, PatchTokenTypes.ADDED_LINE,
                                             PatchTokenTypes.REMOVED_LINE, PatchTokenTypes.NO_NEWLINE_MARKER)

    /**
     * Parses a unified hunk header line. A line of a context hunk or a malformed line gives null.
     * A number out of the `Int` range, or a start and a count with a sum out of it, also gives null.
     * `PatchReader` rejects such a header too.
     */
    fun parse(line: CharSequence): PatchHunkHeader? {
      val match = UNIFIED_HUNK_START.matchEntire(line) ?: return null
      val groups = match.groups
      val beforeStart = groups[1]!!.value.toIntOrNull() ?: return null
      val beforeCount = groups[3]?.value?.let { it.toIntOrNull() ?: return null } ?: 1
      val afterStart = groups[4]!!.value.toIntOrNull() ?: return null
      val afterCount = groups[6]?.value?.let { it.toIntOrNull() ?: return null } ?: 1
      if (beforeStart.toLong() + beforeCount > Int.MAX_VALUE) return null
      if (afterStart.toLong() + afterCount > Int.MAX_VALUE) return null
      val numbersEnd = (groups[6] ?: groups[4])!!.range.toTextRange().endOffset
      return PatchHunkHeader(beforeStart, beforeCount, afterStart, afterCount, TextRange(groups[1]!!.range.first - 1, numbersEnd))
    }
  }
}
