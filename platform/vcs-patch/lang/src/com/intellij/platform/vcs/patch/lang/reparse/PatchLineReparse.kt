// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.reparse

import com.intellij.lang.ASTFactory
import com.intellij.lang.ASTNode
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.lang.lexer.CONTEXT_HUNK_SEPARATOR
import com.intellij.platform.vcs.patch.lang.lexer.HUNK_CAN_START
import com.intellij.platform.vcs.patch.lang.lexer.IN_CONTEXT_HUNK
import com.intellij.platform.vcs.patch.lang.lexer.IN_UNIFIED_HUNK
import com.intellij.platform.vcs.patch.lang.lexer.OUTSIDE_HUNK
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.lexer.isCountedHunkHeader
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.parser.HUNK_START_PREFIXES
import com.intellij.platform.vcs.patch.lang.lexer.stateAfterLine
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.util.isDiffstatLine
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet

/**
 * Returns a new leaf with [newText] for the line [leaf], or null when the file must reparse.
 *
 * The new leaf must give the same tree as a fresh parse of the new file text. So all of these must be true:
 * - [newText] is one [PatchLexer] token of the type of [leaf] in the lexer state before [leaf].
 *   Thus [newText] has no line break.
 * - The lexer state after [newText] is the same as after the old text. So the lines after [leaf] keep their tokens.
 * - A [PatchTokenTypes.HUNK_HEADER] keeps its [HUNK_START_PREFIXES] start or its absence,
 *   because the parser opens a hunk at this start.
 * - A [PatchTokenTypes.FILE_HEADER] keeps its `--- `, `+++ ` or `*** ` start, because the parser and [PatchPathLine] read it.
 * - A [PatchTokenTypes.TEXT] line keeps the diffstat form of [isDiffstatLine], or stays without it, because the parser
 *   wraps a diffstat line into a [PatchPathLine].
 *
 * The lexer state before [leaf] comes from the tree. See [stateBefore].
 */
internal fun reparseLine(leaf: ASTNode, newText: CharSequence): ASTNode? {
  val type = leaf.elementType
  val oldText = leaf.chars
  val state = stateBefore(leaf)
  val stateAfterOldText = stateAfterLine(oldText, state, type) ?: return null
  if (stateAfterLine(newText, state, type) != stateAfterOldText) return null
  if (parserStart(type, oldText) != parserStart(type, newText)) return null
  return ASTFactory.leaf(type, newText.toString())
}

/** Returns the start of a line that the parser reads, or null when the parser reads only the type. */
private fun parserStart(type: IElementType, text: CharSequence): Any? = when (type) {
  PatchTokenTypes.HUNK_HEADER -> HUNK_START_PREFIXES.any { text.startsWith(it) }
  PatchTokenTypes.FILE_HEADER -> text.take(4).toString()
  PatchTokenTypes.TEXT -> isDiffstatLine(text)
  else -> null
}

/**
 * Returns the lexer state after the line before [node]. A run of line breaks does not change the state.
 * The walk goes over the siblings and up to the parents, and it does not go into a [PatchHunk], so it does not lex one.
 */
private fun stateBefore(node: ASTNode): Int {
  var current = node
  while (true) {
    ProgressManager.checkCanceled()
    val previous = TreeUtil.skipElementsBack(current.treePrev, TokenSet.WHITE_SPACE)
    if (previous != null) return stateAfter(lastLine(previous))
    current = current.treeParent ?: return HUNK_CAN_START
    if (current.treeParent == null) return HUNK_CAN_START
  }
}

/** Returns the last line of [node]: a line leaf, a [PatchPathLine] or a [PatchHunk]. A section gives its last line. */
internal fun lastLine(node: ASTNode): ASTNode {
  var line = node
  while (line.elementType == PatchTokenTypes.FILE_SECTION) {
    line = TreeUtil.skipElementsBack(line.lastChildNode, TokenSet.WHITE_SPACE)!!
  }
  return line
}

/**
 * Returns the lexer state after [line], a line leaf, a [PatchPathLine] or a [PatchHunk]. It reads only the text, so a
 * [PatchHunk] stays unparsed:
 * - a [PatchHunk] or a line of it: the state of a context hunk when the hunk starts with the context hunk separator,
 *   else the state of a unified hunk;
 * - a `+++ ` file header: the state where a hunk line opens a hunk without a header;
 * - another line: the state outside a hunk.
 *
 * In a counted hunk, the real state holds the counts that are left. The state of a unified hunk without counts
 * replaces it. That state accepts a subset of the hunk lines of a counted hunk with counts left. For a line after a
 * counted hunk, it lexes each line that is not a hunk line as the real state does. [reparseLine] keeps the token type
 * of the leaf, so the approximation can refuse a reparse, but it never accepts a wrong one.
 */
internal fun stateAfter(line: ASTNode): Int {
  val hunk = if (line.elementType == PatchTokenTypes.HUNK) line else line.treeParent?.takeIf { it.elementType == PatchTokenTypes.HUNK }
  return when {
    hunk != null -> if (hunk.chars.startsWith(CONTEXT_HUNK_SEPARATOR)) IN_CONTEXT_HUNK else IN_UNIFIED_HUNK
    line.chars.startsWith("+++ ") -> HUNK_CAN_START
    else -> OUTSIDE_HUNK
  }
}

/**
 * Returns true when the run of line breaks [space] is in a counted hunk or right after one.
 * A counted hunk has a header that opens a counted hunk in [PatchLexer]. See [isCountedHunkHeader].
 * It reads only the text of the first line of the hunk, so a [PatchHunk] stays unparsed.
 */
internal fun isNearCountedHunk(space: ASTNode): Boolean {
  val parent = space.treeParent
  val hunk = if (parent?.elementType == PatchTokenTypes.HUNK) parent else space.treePrev?.let(::lastLine)?.takeIf { it.elementType == PatchTokenTypes.HUNK }
  if (hunk == null) return false
  return isCountedHunkHeader(firstLine(hunk.chars))
}

/** Returns the first line of [text], without its line break. */
internal fun firstLine(text: CharSequence): CharSequence {
  var end = 0
  while (end < text.length && !StringUtil.isLineBreak(text[end])) end++
  return text.subSequence(0, end)
}
