// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.lang.ASTNode
import com.intellij.openapi.diff.impl.patch.PatchFormatConstants
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.toTextRange
import com.intellij.platform.vcs.patch.lang.psi.util.DIFFSTAT_LINE
import com.intellij.platform.vcs.patch.lang.psi.util.isDiffstatLine
import com.intellij.platform.vcs.patch.lang.psi.util.pathsOfLine
import com.intellij.psi.ContributedReferenceHost
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.resolve.reference.ReferenceProvidersRegistry
import org.jetbrains.annotations.ApiStatus

/**
 * A path line of a patch: a `diff ...` command, a `--- `, `+++ ` or `*** ` file header, an `Index: ` line, or a
 * diffstat line by [isDiffstatLine].
 * [paths] gives the file paths of the line. The references of the paths come from the reference contributors.
 *
 * The path rules, by the start of the line:
 * - `Index: `: the rest of the line, trimmed.
 * - `--- ` and `*** `: the rest of the line cut at the first tab, or at the first space in a line without a tab,
 *   as `PatchReader` cuts it. A word in quotes ends at its closing quote. The surrounding quotes and the
 *   [PatchFormatConstants.A_PREFIX] are removed. [PatchFormatConstants.DEV_NULL] gives no path.
 * - `+++ `: the same rule with the [PatchFormatConstants.B_PREFIX].
 * - `diff --git `: the two words after it. A word can have quotes. The first path loses the `a/` prefix, the second the
 *   `b/` prefix.
 * - another `diff` command: the last two words, without a change.
 * - a diffstat line: the text before the `|`, trimmed. The surrounding quotes and a `.../` prefix of a shortened path
 *   are removed. A rename `old => new` gives the path `new`. A rename `dir/{old => new}/file` gives no path, because
 *   the new path is not one range of the text.
 *
 * A path that is empty after the rules gives no entry.
 * A word in quotes is a Git path in the C-style quoted form: the path decodes its escapes, as in `PatchReader`.
 * A word with a broken escape sequence keeps its escapes.
 *
 * The element is in `intellij.platform.vcs.patch.lang`, so the PSI is the same on both sides of split mode.
 */
@ApiStatus.Internal
class PatchPathLine internal constructor(node: ASTNode) : PatchElement(node), ContributedReferenceHost {
  /**
   * A file path of a header line.
   * [range] is relative to the element and covers the word as written, with the prefix and the quotes.
   * [path] is the file path without the `a/` or `b/` prefix and without the quotes, with the escapes decoded.
   * [writtenPath] is the same path as written, with the escapes. It is [path] for a path without escapes.
   * [shortened] is true when [path] is a diffstat path that lost its `.../` prefix. It is then the end of a longer path.
   */
  class PatchPath internal constructor(
    internal val range: TextRange,
    internal val path: String,
    internal val shortened: Boolean = false,
    internal val writtenPath: String = path,
  ) {
    /**
     * Returns the range of [writtenPath] in [lineText], the text of the line of the path.
     * It is the end of [range] without the closing quote, so it excludes the prefix and the quotes.
     */
    fun pathRange(lineText: CharSequence): TextRange {
      val quoted = range.length >= 2 && lineText[range.startOffset] == '"' && lineText[range.endOffset - 1] == '"'
      val end = range.endOffset - if (quoted) 1 else 0
      return TextRange(end - writtenPath.length, end)
    }
  }

  internal fun paths(): List<PatchPath> = pathsOf(text)

  /**
   * Returns the range of the count of a diffstat line, relative to the element: `2 +-` or `Bin 0 -> 12 bytes`.
   * Returns null for another line.
   */
  internal fun diffstatCountRange(): TextRange? {
    return DIFFSTAT_LINE.matchEntire(text)?.groups?.get(2)?.range?.toTextRange()
  }

  override fun getReferences(): Array<PsiReference> = ReferenceProvidersRegistry.getReferencesFromProviders(this)

  companion object {
    /** Returns the paths of the line [text] by the path rules of [PatchPathLine]. The ranges are relative to [text]. */
    fun pathsOf(text: String): List<PatchPath> = pathsOfLine(text)
  }
}
