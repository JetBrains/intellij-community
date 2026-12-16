// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.ast.docstring

import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.jetbrains.python.ast.PyAstStringLiteralExpression
import org.jetbrains.annotations.ApiStatus
import java.util.regex.Pattern

/**
 * Finds the Sphinx markup inside docstrings and line comments that natural-language analysis must skip.
 * See the [reStructuredText primer](https://www.sphinx-doc.org/en/master/usage/restructuredtext/basics.html).
 */
@ApiStatus.Internal
object SphinxMarkup {
  /**
   * Directives that carry prose as their argument, such as `.. note:: Close the socket.`. Only their marker is
   * markup. Every other directive, such as `.. code-block:: python` or `.. image:: logo.png`, carries a code or a
   * path argument, so the whole line is markup.
   */
  private const val PROSE_DIRECTIVE_NAMES =
    "note|warning|tip|caution|important|attention|hint|danger|error|admonition|seealso|rubric|topic|sidebar|" +
    "deprecated|versionadded|versionchanged|versionremoved"

  /**
   * Any reST inline role, not just a Python-domain one. It also covers `` :ref:`label` ``, `` :doc:`/index` `` and
   * `` :envvar:`PATH` ``. Used only for natural-language exclusion, because the target of such a role is never
   * prose. References and tag highlighting stay narrow, so only a Python object becomes a reference.
   */
  private const val ANY_ROLE = ":[\\w.+-]+(?::[\\w.+-]+)*:`[^`\\n]+`"

  /** The marker of a prose-carrying directive. The argument after it stays available to the grammar checker. */
  private const val PROSE_DIRECTIVE_MARKER = "^[ \\t]*\\.\\.[ \\t]+(?:$PROSE_DIRECTIVE_NAMES)::"

  /** A whole directive line whose argument is code, a path or an option, such as `.. code-block:: python`. */
  private const val OTHER_DIRECTIVE_LINE =
    "^[ \\t]*\\.\\.[ \\t]+(?!(?:$PROSE_DIRECTIVE_NAMES)::)[\\w.+-]+(?::[\\w.+-]+)*::.*"

  private const val DOCSTRING_MARKUP = "$ANY_ROLE|$PROSE_DIRECTIVE_MARKER|$OTHER_DIRECTIVE_LINE"

  /**
   * Matches the Sphinx markup of a docstring. Used to exclude the markup from natural-language analysis where the
   * coordinates are relative to the extracted text rather than to the PSI element.
   */
  @JvmField
  val DOCSTRING_MARKUP_PATTERN: Pattern = Pattern.compile(DOCSTRING_MARKUP, Pattern.MULTILINE)

  /**
   * Matches the Sphinx markup of a line comment, which is a role only. A directive pattern anchors on the start of a
   * line, and the text of a comment starts with the `#` marker, so a directive can never match there. Sphinx does
   * not read a `#` comment either, so a directive in one is not markup.
   */
  @JvmField
  val COMMENT_MARKUP_PATTERN: Pattern = Pattern.compile(ANY_ROLE)

  private val DOCSTRING_MARKUP_REGEX = DOCSTRING_MARKUP_PATTERN.toRegex()

  private val COMMENT_MARKUP_REGEX = COMMENT_MARKUP_PATTERN.toRegex()

  /**
   * Returns the element-relative ranges of the Sphinx markup so the spellchecker can skip both the role keyword and
   * the referenced names. The ranges are sorted and they do not overlap.
   */
  fun findMarkupRanges(host: PyAstStringLiteralExpression): List<TextRange> =
    mapValueRanges(host) { text, offset -> DOCSTRING_MARKUP_REGEX.findAll(text).map { it.toTextRange(offset) }.toList() }

  fun findMarkupRanges(comment: PsiComment): List<TextRange> =
    COMMENT_MARKUP_REGEX.findAll(comment.text).map { it.toTextRange(0) }.toList()

  /**
   * Applies [mapper] to the raw text of every string element of [host], and returns the concatenated result.
   * An offset in the result is relative to the start of [host]. A range that a language injection covers, such as
   * the body of a `.. code-block:: python` directive or a doctest line, is skipped: Sphinx reads no markup there.
   */
  fun <T> mapValueRanges(host: PyAstStringLiteralExpression, mapper: (String, Int) -> List<T>): List<T> {
    val valueRanges = host.stringValueTextRanges
    if (valueRanges.isEmpty()) return emptyList()
    val hostText = host.text
    val injected = injectedRanges(host)
    val result = ArrayList<T>()
    for (valueRange in valueRanges) {
      if (injected.any { it.intersects(valueRange) }) {
        // Split the value around the injected fragments and map each remaining piece on its own.
        for (piece in subtractRanges(valueRange, injected)) {
          result.addAll(mapper(piece.substring(hostText), piece.startOffset))
        }
      }
      else {
        result.addAll(mapper(valueRange.substring(hostText), valueRange.startOffset))
      }
    }
    return result
  }

  private fun injectedRanges(host: PsiElement): List<TextRange> {
    val files = InjectedLanguageManager.getInstance(host.project).getInjectedPsiFiles(host) ?: return emptyList()
    return files.map { it.second }
  }

  private fun subtractRanges(range: TextRange, holes: List<TextRange>): List<TextRange> {
    val overlaps = holes.mapNotNull { range.intersection(it) }.filterNot { it.isEmpty }.sortedBy { it.startOffset }
    val result = ArrayList<TextRange>()
    var current = range.startOffset
    for (hole in overlaps) {
      if (hole.startOffset > current) result.add(TextRange(current, hole.startOffset))
      current = maxOf(current, hole.endOffset)
    }
    if (current < range.endOffset) result.add(TextRange(current, range.endOffset))
    return result
  }

  private fun MatchResult.toTextRange(offset: Int): TextRange = TextRange(range.first + offset, range.last + 1 + offset)
}
