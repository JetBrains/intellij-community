// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.reparse

import com.intellij.lang.ASTNode
import com.intellij.lang.PsiBuilderFactory
import com.intellij.openapi.progress.ProgressManager
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.HUNK_CAN_START
import com.intellij.platform.vcs.patch.lang.lexer.stateAfterLine
import com.intellij.platform.vcs.patch.lang.parser.HUNK_START_PREFIXES
import com.intellij.platform.vcs.patch.lang.parser.HUNK_TOKENS
import com.intellij.platform.vcs.patch.lang.parser.endsSection
import com.intellij.platform.vcs.patch.lang.parser.isSectionHeader
import com.intellij.platform.vcs.patch.lang.parser.opensNewHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.PatchParserDefinition
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.psi.TokenType
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet

/** A [PatchFileSection] reparses alone only when it starts with one of these lines. */
private val SECTION_START_PREFIXES: Array<String> = arrayOf("diff ", "Index: ")

/**
 * Returns true when [newText] can replace the text of [block], a [PatchHunk] or a [PatchFileSection], with no change
 * of the tree outside [block]. The check reads only the start of the texts, except for a hunk.
 *
 * The old text and [newText] must start with the same line kind:
 * - A [PatchHunk] starts with a header of one of the [HUNK_START_PREFIXES]. Such a header has the same token in
 *   each lexer state, so the line before the hunk does not change it. A hunk without a header depends on the line
 *   before it, so it never reparses alone.
 * - A [PatchFileSection] starts with a `diff ` or an `Index: ` line, for the same reason. A section that starts at a
 *   `--- ` or `*** ` file header never reparses alone: after a context hunk, such a line can be a range line.
 *
 * A hunk of the same start kind ends in the same lexer state, so the line after it still ends it.
 * [newText] alone must then lex as one hunk, see [isOneHunk]. The check is here, because a hunk is lazy: the reparse
 * makes an unparsed node of [newText].
 * A section can end in another state or without a hunk. [isValidPatchBlock] checks it on the parsed section.
 */
internal fun isReparseablePatchBlock(block: ASTNode, newText: CharSequence): Boolean {
  val type = block.elementType
  val start = blockStart(type, block.chars) ?: return false
  if (blockStart(type, newText) != start) return false
  return type != PatchTokenTypes.HUNK || isOneHunk(newText)
}

/**
 * Returns true when the parser makes one [PatchHunk] of all of [text]: each line is a hunk token in the lexer state
 * of a hunk start, only the first line opens a hunk, and [text] ends with a line, not with line breaks.
 */
private fun isOneHunk(text: CharSequence): Boolean {
  val lexer = PatchLexer()
  lexer.start(text, 0, text.length, HUNK_CAN_START)
  var first = true
  var lastType: IElementType? = null
  while (true) {
    ProgressManager.checkCanceled()
    val type = lexer.tokenType ?: break
    if (type != TokenType.WHITE_SPACE) {
      if (type !in HUNK_TOKENS) return false
      if (!first && opensNewHunk(type, text, lexer.tokenStart)) return false
      first = false
    }
    lastType = type
    lexer.advance()
  }
  return lastType != null && lastType != TokenType.WHITE_SPACE
}

/**
 * Returns true when [newBlock], the result of [parsePatchBlocks], is one block of the type of [oldBlock], and the
 * tree after [oldBlock] stays the same with [newBlock].
 * For a section, the next line must keep its token and the lexer state after it, see [stateAfterLine].
 * The parser must also end the new section at that next line, see [endsSection].
 */
internal fun isValidPatchBlock(oldBlock: ASTNode, newBlock: ASTNode): Boolean {
  if (newBlock.elementType != oldBlock.elementType || newBlock.treeNext != null) return false
  if (newBlock.elementType != PatchTokenTypes.FILE_SECTION) return true
  val next = nextLine(oldBlock)?.let { if (it.elementType == PatchTokenTypes.PATH_LINE) it.firstChildNode else it } ?: return true
  if (next.elementType == PatchTokenTypes.HUNK) return false
  val oldState = stateAfterLine(next.chars, stateAfter(lastLine(oldBlock)), next.elementType)
  val newState = stateAfterLine(next.chars, stateAfter(lastLine(newBlock)), next.elementType)
  return oldState != null && oldState == newState && endsSection(next, newBlock)
}

/**
 * Parses [text] as a whole patch and returns the first node of the file level.
 * The siblings of this node stay after it, so [isValidPatchBlock] can see them.
 */
internal fun parsePatchBlocks(text: CharSequence): ASTNode {
  val definition = PatchParserDefinition()
  val builder = PsiBuilderFactory.getInstance().createBuilder(definition, PatchLexer(), text)
  return definition.createParser(null).parse(PatchTokenTypes.FILE, builder).firstChildNode
}

private fun blockStart(type: IElementType, text: CharSequence): String? {
  val starts = if (type == PatchTokenTypes.HUNK) HUNK_START_PREFIXES else SECTION_START_PREFIXES
  return starts.firstOrNull { text.startsWith(it) }
}

/**
 * Returns the first line after [node]: a line leaf, a [PatchPathLine] or a [PatchHunk], or null at the end of the file.
 * The walk does not go into a [PatchHunk].
 */
private fun nextLine(node: ASTNode): ASTNode? {
  var next = TreeUtil.skipElements(node.treeNext, TokenSet.WHITE_SPACE)
  while (next != null && next.elementType == PatchTokenTypes.FILE_SECTION) next = next.firstChildNode
  return next
}

/** Returns true when the parser ends [section] at [line], the first line after it. See [endsSection]. */
private fun endsSection(line: ASTNode, section: ASTNode): Boolean {
  val children = section.getChildren(null)
  val hasHunk = children.any { it.elementType == PatchTokenTypes.HUNK }
  val hasHeader = children.any { it.elementType == PatchTokenTypes.PATH_LINE && isSectionHeader(it.firstChildNode.elementType) }
  return endsSection(line.elementType, line.chars, 0, hasHeader, hasHunk)
}
