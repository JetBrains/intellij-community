// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.toTextRange
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.lineBreakEnd
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.psi.PsiElement
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import org.jetbrains.annotations.ApiStatus

/**
 * The numbers of a unified hunk header `@@ -a,b +c,d @@`.
 * The starts are 1-based as written. An omitted count is 1.
 * [numbersRange] covers `-a,b +c,d` and is relative to the start of the line.
 *
 * The counted hunks of [com.intellij.platform.vcs.patch.lang.lexer.PatchLexer] and the hunk line navigation use
 * this parser.
 */
@ApiStatus.Internal
class PatchHunkHeader(
  val beforeStart: Int,
  val beforeCount: Int,
  val afterStart: Int,
  val afterCount: Int,
  val numbersRange: TextRange,
) {
  /**
   * A line of a hunk body. [range] is in file offsets and covers the line with its prefix.
   * An empty line inside the hunk is a [PatchTokenTypes.CONTEXT_LINE] with an empty range at its start.
   */
  class PatchHunkLine(val tokenType: IElementType, val range: TextRange)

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

    /**
     * The body of the hunk of the [header] leaf: the lines of [PatchStructure.hunkLinesOf].
     * A line break sequence with `k` line breaks between two hunk lines gives `k - 1` empty context lines, as
     * `PatchReader` reads an empty line inside a hunk. The line breaks after the last hunk line give none.
     * A [PatchTokenTypes.NO_NEWLINE_MARKER] is in the list with its own type.
     */
    fun bodyOf(header: PsiElement): List<PatchHunkLine> {
      val lines = ArrayList<PatchHunkLine>()
      for (element in PatchStructure.hunkLinesOf(header)) {
        val type = element.node.elementType
        if (type == TokenType.WHITE_SPACE) addEmptyLines(element, lines) else lines.add(PatchHunkLine(type, element.textRange))
      }
      return lines
    }

    private fun addEmptyLines(lineBreaks: PsiElement, lines: MutableList<PatchHunkLine>) {
      val text = lineBreaks.text
      val start = lineBreaks.textRange.startOffset
      var index = 0
      while (index < text.length) {
        index = lineBreakEnd(text, index, text.length)
        if (index < text.length) {
          lines.add(PatchHunkLine(PatchTokenTypes.CONTEXT_LINE, TextRange.from(start + index, 0)))
        }
      }
    }
  }
}
