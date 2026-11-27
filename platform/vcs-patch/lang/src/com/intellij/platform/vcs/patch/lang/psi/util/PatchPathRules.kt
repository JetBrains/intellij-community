// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi.util

import com.intellij.openapi.diff.impl.patch.PatchFormatConstants
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.toTextRange
import com.intellij.openapi.vcs.util.paths.PathUnescapeUtil
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine.PatchPath
import org.jetbrains.annotations.ApiStatus

private const val INDEX_PREFIX = "Index: "
private const val GIT_COMMAND_PREFIX = "diff --git "
private const val SHORTENED_PATH_PREFIX = ".../"
private const val RENAME_ARROW = " => "

/** Returns the paths of the line [text] by the path rules of [PatchPathLine]. The ranges are relative to [text]. */
internal fun pathsOfLine(text: String): List<PatchPath> = when {
  text.startsWith(INDEX_PREFIX) -> listOfNotNull(indexPath(text))
  text.startsWith("--- ") || text.startsWith("*** ") -> listOfNotNull(filePath(text, PatchFormatConstants.A_PREFIX))
  text.startsWith("+++ ") -> listOfNotNull(filePath(text, PatchFormatConstants.B_PREFIX))
  text.startsWith(GIT_COMMAND_PREFIX) -> gitCommandPaths(text)
  text.startsWith("diff ") -> words(text, 0).drop(1).takeLast(2).mapNotNull { pathOf(text, it, "") }
  isDiffstatLine(text) -> listOfNotNull(diffstatPath(text))
  else -> emptyList()
}

/** Returns [text] with its Git path escapes decoded by [PathUnescapeUtil], or null for a broken escape sequence. */
@ApiStatus.Internal
fun unescapeOrNull(text: String): String? =
  try {
    PathUnescapeUtil.unescape(text)
  }
  catch (_: IllegalArgumentException) {
    null
  }

private fun indexPath(text: String): PatchPath? {
  val range = trimmed(text, INDEX_PREFIX.length, text.length)
  return if (range.isEmpty) null else PatchPath(range, range.substring(text))
}

private fun filePath(text: String, prefix: String): PatchPath? = pathOf(text, headerWord(text, 4), prefix)

private fun diffstatPath(text: String): PatchPath? {
  var range = DIFFSTAT_LINE.matchEntire(text)?.groups?.get(1)?.range?.toTextRange() ?: return null
  val arrow = text.indexOf(RENAME_ARROW, range.startOffset)
  if (arrow in range.startOffset until range.endOffset) {
    if (range.substring(text).contains('{')) return null
    range = trimmed(text, arrow + RENAME_ARROW.length, range.endOffset)
  }
  val shortened = range.substring(text).removePrefix("\"").startsWith(SHORTENED_PATH_PREFIX)
  val path = pathOf(text, range, SHORTENED_PATH_PREFIX) ?: return null
  return if (shortened) PatchPath(path.range, path.path, shortened = true, writtenPath = path.writtenPath) else path
}

private fun gitCommandPaths(text: String): List<PatchPath> {
  val words = words(text, GIT_COMMAND_PREFIX.length)
  return listOfNotNull(
    words.getOrNull(0)?.let { pathOf(text, it, PatchFormatConstants.A_PREFIX) },
    words.getOrNull(1)?.let { pathOf(text, it, PatchFormatConstants.B_PREFIX) },
  )
}

/**
 * Returns the range of the header word that starts at [start], as `PatchReader` cuts it: the text up to the first tab,
 * or up to the first space in a line without a tab, trimmed. A word in quotes ends at its closing quote.
 */
private fun headerWord(text: String, start: Int): TextRange {
  val from = trimmed(text, start, text.length).startOffset
  if (from < text.length && text[from] == '"') return words(text, from).first()
  val tab = text.indexOf('\t', from)
  val end = if (tab >= 0) tab else text.indexOf(' ', from).takeIf { it >= 0 } ?: text.length
  return trimmed(text, from, end)
}

/**
 * Returns the path of the word at [range], without the quotes and the [prefix], or null when no path is left.
 * The path of a word in quotes decodes its escapes.
 */
private fun pathOf(text: String, range: TextRange, prefix: String): PatchPath? {
  if (range.isEmpty) return null
  val quotedWord = range.substring(text)
  val word = quotedWord.removeSurrounding("\"")
  if (word == PatchFormatConstants.DEV_NULL) return null
  val writtenPath = word.removePrefix(prefix)
  if (writtenPath.isEmpty()) return null
  if (word.length == quotedWord.length) return PatchPath(range, writtenPath)
  val decoded = unescapeOrNull(quotedWord) ?: word
  if (decoded == PatchFormatConstants.DEV_NULL) return null
  val path = decoded.removePrefix(prefix)
  if (path.isEmpty()) return null
  return PatchPath(range, path, writtenPath = writtenPath)
}

/** Splits the text from [start] into words at spaces and tabs. A word in quotes can hold a space. */
private fun words(text: String, start: Int): List<TextRange> {
  val result = ArrayList<TextRange>()
  var index = start
  while (index < text.length) {
    if (text[index] == ' ' || text[index] == '\t') {
      index++
      continue
    }
    val wordStart = index
    if (text[index] == '"') {
      index++
      while (index < text.length && text[index] != '"') {
        if (text[index] == '\\') index++
        index++
      }
      index = minOf(index + 1, text.length)
    }
    else {
      while (index < text.length && text[index] != ' ' && text[index] != '\t') index++
    }
    result += TextRange(wordStart, index)
  }
  return result
}

private fun trimmed(text: String, start: Int, end: Int): TextRange {
  var from = start
  var to = end
  while (from < to && text[from].isWhitespace()) from++
  while (to > from && text[to - 1].isWhitespace()) to--
  return TextRange(from, to)
}
