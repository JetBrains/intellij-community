// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.fence

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/**
 * Returns the range of the lines of the hunk at [range], up to the end of the last hunk line.
 * When the hunk [hasHeader], the range starts at the line after the hunk header line. Otherwise it starts at the hunk start.
 * Returns null for a hunk with no hunk line.
 */
@ApiStatus.Internal
fun hunkLines(range: TextRange, text: CharSequence, hasHeader: Boolean): TextRange? {
  val start = if (hasHeader) {
    val headerEnd = StringUtil.indexOf(text, '\n', range.startOffset, range.endOffset)
    if (headerEnd < 0) return null
    headerEnd + 1
  }
  else {
    range.startOffset
  }
  var end = range.endOffset
  while (end > start && (text[end - 1] == '\n' || text[end - 1] == '\r')) end--
  return TextRange(start, end).takeUnless { it.isEmpty }
}

/** Returns the hunk line leaves of [hunk] with their token types, in text order. */
@ApiStatus.Internal
fun lineLeaves(hunk: PatchHunk): Sequence<Pair<IElementType, TextRange>> =
  SyntaxTraverser.psiTraverser(hunk).filter { it.firstChild == null }.asSequence().map { it.node.elementType to it.textRange }

/**
 * Returns the runs of the hunk lines in [lines] with the row renderer of their kind, see [PatchFenceFrameRenderer.ofKind].
 * A context line has no row renderer and ends a run. Two lines of one kind join when only a line break of [text] is between them.
 */
@ApiStatus.Internal
fun rowRuns(lines: Sequence<Pair<IElementType, TextRange>>, text: CharSequence): List<Pair<PatchFenceFrameRenderer, TextRange>> {
  val runs = ArrayList<Pair<PatchFenceFrameRenderer, TextRange>>()
  var previous: PatchFenceFrameRenderer? = null
  for ((type, range) in lines) {
    if (type == TokenType.WHITE_SPACE && isLineBreak(text, range)) continue
    val renderer = HunkLineKind.of(type)?.let(PatchFenceFrameRenderer::ofKind)
    if (renderer != null && renderer == previous) {
      runs[runs.lastIndex] = renderer to TextRange(runs.last().second.startOffset, range.endOffset)
    }
    else if (renderer != null) {
      runs += renderer to range
    }
    previous = renderer
  }
  return runs
}

private fun isLineBreak(text: CharSequence, range: TextRange): Boolean {
  val gap = text.subSequence(range.startOffset, range.endOffset).toString()
  return gap == "\n" || gap == "\r\n" || gap == "\r"
}
