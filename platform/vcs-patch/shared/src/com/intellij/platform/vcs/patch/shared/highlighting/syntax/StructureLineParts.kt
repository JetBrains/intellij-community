// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.syntax

import com.intellij.openapi.diff.impl.patch.PatchFormatConstants
import com.intellij.openapi.util.TextRange
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.util.isDiffstatLine
import com.intellij.psi.tree.IElementType
import com.intellij.util.text.CharArrayUtil

/** The field names of the preface lines with a [PatchTokenTypes.TEXT] token. */
private val TEXT_FIELD_NAMES = listOf(
  "From:",
  "Date:",
  "Subject:",
  PatchFormatConstants.ADDITIONAL_PREFIX,
  PatchFormatConstants.ADD_INFO_HEADER.trimEnd(),
)

private const val INDEX_FIELD_NAME = "Index:"

/**
 * Returns the length of the field name at the start of a preface line, or 0.
 * The field name ends with a colon, and a space or the line end comes after it.
 * The field names are `From:`, `Date:` and `Subject:` of a `git format-patch` mail,
 * and `Index:`, `IDEA additional info:` and `Subsystem:` of an IDEA patch.
 * The first line `From <hash> <date>` of a mail has no colon, so it is no field name.
 * The `<+>` prefix of an additional info line also counts as a field name. Any text can come after it.
 */
internal fun fieldNameLength(tokenType: IElementType, text: CharSequence, start: Int, end: Int): Int {
  if (tokenType == PatchTokenTypes.TEXT && CharArrayUtil.regionMatches(text, start, end, PatchFormatConstants.ADD_INFO_LINE_START)) {
    return PatchFormatConstants.ADD_INFO_LINE_START.length
  }
  val names = when (tokenType) {
    PatchTokenTypes.TEXT -> TEXT_FIELD_NAMES
    PatchTokenTypes.INDEX_LINE -> listOf(INDEX_FIELD_NAME)
    else -> return 0
  }
  val name = names.firstOrNull { CharArrayUtil.regionMatches(text, start, end, it) } ?: return 0
  val nameEnd = start + name.length
  return if (nameEnd == end || text[nameEnd] == ' ') name.length else 0
}

/** A part of a structure line by [structureLineParts]. */
internal class LinePart(val start: Int, val end: Int, val tokenType: IElementType)

/**
 * Splits the structure line from [start] to [end] of [text] into parts in text order, or returns null for one part.
 * The field name by [fieldNameLength] gets [PatchTokenTypes.FIELD_NAME]. Each path by [PatchPathLine.pathsOf] gets
 * [PatchTokenTypes.FILE_PATH] over its [PatchPathLine.PatchPath.pathRange], without the `a/` or `b/` prefix and the quotes.
 * The rest keeps [tokenType]. No part is empty.
 *
 * A [PatchTokenTypes.TEXT] line gets paths only when it is a diffstat line by [isDiffstatLine], as in the PSI.
 */
internal fun structureLineParts(tokenType: IElementType, text: CharSequence, start: Int, end: Int): List<LinePart>? {
  val nameEnd = start + fieldNameLength(tokenType, text, start, end)
  val paths = linePathRanges(tokenType, text, start, end)
  if (nameEnd == start && paths.isEmpty()) return null
  val parts = ArrayList<LinePart>()
  if (nameEnd > start) parts += LinePart(start, nameEnd, PatchTokenTypes.FIELD_NAME)
  var offset = nameEnd
  for (path in paths) {
    val pathStart = maxOf(start + path.startOffset, offset)
    val pathEnd = start + path.endOffset
    if (pathStart >= pathEnd) continue
    if (offset < pathStart) parts += LinePart(offset, pathStart, tokenType)
    parts += LinePart(pathStart, pathEnd, PatchTokenTypes.FILE_PATH)
    offset = pathEnd
  }
  if (offset < end) parts += LinePart(offset, end, tokenType)
  return parts
}

private fun linePathRanges(tokenType: IElementType, text: CharSequence, start: Int, end: Int): List<TextRange> {
  val line = when (tokenType) {
    PatchTokenTypes.COMMAND, PatchTokenTypes.FILE_HEADER, PatchTokenTypes.INDEX_LINE -> text.subSequence(start, end)
    PatchTokenTypes.TEXT -> text.subSequence(start, end).takeIf(::isDiffstatLine) ?: return emptyList()
    else -> return emptyList()
  }
  val lineText = line.toString()
  return PatchPathLine.pathsOf(lineText).map { it.pathRange(lineText) }
}
