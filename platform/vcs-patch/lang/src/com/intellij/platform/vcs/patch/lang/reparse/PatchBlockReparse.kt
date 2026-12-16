// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.reparse

import com.intellij.lang.ASTNode
import com.intellij.lang.PsiBuilderFactory
import com.intellij.openapi.progress.ProgressManager
import com.intellij.platform.vcs.patch.lang.lexer.CONTEXT_HUNK_SEPARATOR
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.HUNK_CAN_START
import com.intellij.platform.vcs.patch.lang.lexer.lineBreakEnd
import com.intellij.platform.vcs.patch.lang.lexer.lineToken
import com.intellij.platform.vcs.patch.lang.parser.HUNK_START_PREFIXES
import com.intellij.platform.vcs.patch.lang.parser.HUNK_TOKENS
import com.intellij.platform.vcs.patch.lang.parser.SectionFormat
import com.intellij.platform.vcs.patch.lang.parser.SectionHeader
import com.intellij.platform.vcs.patch.lang.parser.Step
import com.intellij.platform.vcs.patch.lang.parser.endsSection
import com.intellij.platform.vcs.patch.lang.parser.opensNewHunk
import com.intellij.platform.vcs.patch.lang.parser.opensTrailingText
import com.intellij.platform.vcs.patch.lang.parser.startsFile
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
 *   An `Index: ` line after a hunk or after a header pair stays in the open section, and a section starts at it only
 *   with the lines of [isPendingSectionShape] after it. [isValidPatchBlock] checks the shape on the parsed section.
 *
 * [newText] alone must lex as one hunk, see [stateAfterOneHunk]. The text after the hunk must keep its tokens with
 * the lexer state after [newText], see [keepsTextAfter]. A counted hunk ends in a state with the counts that are left.
 * The check is here, because a hunk is lazy: the reparse makes an unparsed node of [newText].
 * A section can end in another state or without a hunk. [isValidPatchBlock] checks it on the parsed section.
 */
internal fun isReparseablePatchBlock(block: ASTNode, newText: CharSequence): Boolean {
  val type = block.elementType
  val start = blockStart(type, block.chars) ?: return false
  if (blockStart(type, newText) != start) return false
  if (type != PatchTokenTypes.HUNK) return true
  val newState = stateAfterOneHunk(newText) ?: return false
  val oldState = stateAfterOneHunk(block.chars) ?: return false
  return keepsTextAfter(block, oldState, newState)
}

/**
 * Returns true when the text after [block] keeps its tokens, while the lexer state after [block] changes from [oldState]
 * to [newState]. Equal states keep them. Otherwise, one line break must follow [block], and then the next line or the
 * end of the file. More line breaks can become empty lines of a counted hunk.
 * The next line must give the same token type and the same state after it in both states. The check reads only the
 * text of the next line, so a next [PatchHunk] stays unparsed.
 */
private fun keepsTextAfter(block: ASTNode, oldState: Int, newState: Int): Boolean {
  if (oldState == newState) return true
  val space = nextInTextOrder(block) ?: return true
  if (space.elementType != TokenType.WHITE_SPACE) return false
  val lineBreaks = space.chars
  if (lineBreaks.isEmpty() || lineBreakEnd(lineBreaks, 0, lineBreaks.length) != lineBreaks.length) return false
  var next = nextInTextOrder(space) ?: return true
  while (next.elementType != PatchTokenTypes.HUNK) next = next.firstChildNode ?: break
  val line = firstLine(next.chars)
  val oldToken = lineToken(line, oldState) ?: return false
  return oldToken == lineToken(line, newState)
}

/** Returns the node after [node] in the text order: its next sibling, or the next sibling of a parent. */
private fun nextInTextOrder(node: ASTNode): ASTNode? {
  var current = node
  while (true) {
    current.treeNext?.let { return it }
    current = current.treeParent ?: return null
  }
}

/**
 * Returns the lexer state after [text] when the parser makes one [PatchHunk] of all of [text], else null.
 * Each line must be a hunk token in the lexer state of a hunk start, only the first line opens a hunk, and [text]
 * must end with a line, not with line breaks.
 */
private fun stateAfterOneHunk(text: CharSequence): Int? {
  val lexer = PatchLexer()
  lexer.start(text, 0, text.length, HUNK_CAN_START)
  var first = true
  var lastType: IElementType? = null
  while (true) {
    ProgressManager.checkCanceled()
    val type = lexer.tokenType ?: break
    if (type != TokenType.WHITE_SPACE) {
      if (type !in HUNK_TOKENS) return null
      if (!first && opensNewHunk(type, text, lexer.tokenStart)) return null
      first = false
    }
    lastType = type
    lexer.advance()
  }
  return if (lastType != null && lastType != TokenType.WHITE_SPACE) lexer.state else null
}

/**
 * Returns the lexer state after [text], the text of a [PatchFileSection] that starts with one of the
 * [SECTION_START_PREFIXES]. Such a line has the same token in each lexer state, so the lexer starts at the text start.
 */
private fun stateAfterSection(text: CharSequence): Int {
  val lexer = PatchLexer()
  lexer.start(text, 0, text.length, HUNK_CAN_START)
  while (lexer.tokenType != null) {
    ProgressManager.checkCanceled()
    lexer.advance()
  }
  return lexer.state
}

/**
 * Returns true when [newBlock], the result of [parsePatchBlocks], is one block of the type of [oldBlock], and the
 * tree outside [oldBlock] stays the same with [newBlock].
 * For a section, the text after it must keep its tokens with the lexer state after the new text, see [keepsTextAfter]
 * and [stateAfterSection]. The parser must also end the new section at the next line, see [endsSectionAt].
 * A section that starts at an `Index: ` line that stays in the section before it, see [joinedSectionBefore], must keep
 * the shape of [isPendingSectionShape], because the parser starts a section at such a line only with this shape.
 */
internal fun isValidPatchBlock(oldBlock: ASTNode, newBlock: ASTNode): Boolean {
  if (newBlock.elementType != oldBlock.elementType || newBlock.treeNext != null) return false
  if (newBlock.elementType != PatchTokenTypes.FILE_SECTION) return true
  if (!keepsTextAfter(oldBlock, stateAfterSection(oldBlock.chars), stateAfterSection(newBlock.chars))) return false
  if (newBlock.chars.startsWith("Index: ")) {
    val before = joinedSectionBefore(oldBlock)
    if (before != null && !isPendingSectionShape(newBlock, sectionFormatOf(before))) return false
  }
  val next = nextLine(oldBlock)?.let { if (it.elementType == PatchTokenTypes.PATH_LINE) it.firstChildNode else it } ?: return true
  return next.elementType != PatchTokenTypes.HUNK && endsSectionAt(next, newBlock)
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

/**
 * Returns true when the parser ends [section] at [line], the first line after it, and keeps the tree after [line].
 * See [endsSection].
 * A text line can follow the section only as trailing text, see [opensTrailingText]. The old tree tells that the
 * run of trailing text after the section has no hunk after it, because the section would hold the run otherwise.
 * An `Index: ` line after a hunk or after the header pair of [section] stays in it. It keeps the tree after it when it
 * is in the old run of trailing text, or when it starts the next section with the shape of [isPendingSectionShape].
 * Another `Index: ` line starts the next section, so it must start one in the old tree.
 */
private fun endsSectionAt(line: ASTNode, section: ASTNode): Boolean {
  val hasHunk = hasHunk(section)
  val header = sectionHeaderOf(section)
  val format = sectionFormatOf(section)
  if (line.elementType == PatchTokenTypes.INDEX_LINE) {
    val nextSection = line.treeParent.treeParent.takeIf { it.elementType == PatchTokenTypes.FILE_SECTION }
    return when {
      nextSection == null -> hasHunk
      endsSection(line.elementType, line.chars, 0, header, hasHunk, format) -> true
      else -> isPendingSectionShape(nextSection, format)
    }
  }
  return endsSection(line.elementType, line.chars, 0, header, hasHunk, format) || opensTrailingText(line.elementType, hasHunk)
}

private fun hasHunk(section: ASTNode): Boolean = section.getChildren(null).any { it.elementType == PatchTokenTypes.HUNK }

/** Returns the [SectionHeader] of [section] after all of its lines. */
private fun sectionHeaderOf(section: ASTNode): SectionHeader =
  section.getChildren(null).fold(SectionHeader.NONE) { header, child ->
    if (child.elementType == PatchTokenTypes.PATH_LINE) header.afterLine(child.firstChildNode.elementType) else header
  }

/**
 * Returns the [SectionFormat] of [section]: the format of its first file header, or else of its first hunk, as
 * [com.intellij.platform.vcs.patch.lang.parser.PatchStructureTracker] sets it. The check reads only the start of a
 * hunk, so the hunk stays unparsed.
 */
private fun sectionFormatOf(section: ASTNode): SectionFormat {
  for (child in section.getChildren(null)) {
    when {
      child.elementType == PatchTokenTypes.HUNK ->
        return if (child.chars.startsWith(CONTEXT_HUNK_SEPARATOR)) SectionFormat.CONTEXT else SectionFormat.UNIFIED
      child.elementType == PatchTokenTypes.PATH_LINE && child.firstChildNode.elementType == PatchTokenTypes.FILE_HEADER ->
        return if (child.chars.startsWith("*** ")) SectionFormat.CONTEXT else SectionFormat.UNIFIED
    }
  }
  return SectionFormat.UNKNOWN
}

/**
 * Returns the section before [block] when the first line of [block], an `Index: ` line, stays in it: a section with a
 * hunk or a header pair, with only text lines and path lines between it and [block]. See [Step.startsPendingSection].
 */
private fun joinedSectionBefore(block: ASTNode): ASTNode? {
  var previous = block.treePrev
  while (previous != null && previous.elementType in TRAILING_TEXT_NODES) previous = previous.treePrev
  if (previous == null || previous.elementType != PatchTokenTypes.FILE_SECTION) return null
  return previous.takeIf { hasHunk(it) || sectionHeaderOf(it) == SectionHeader.PAIR }
}

/**
 * Returns true when [section] starts with the lines where the parser starts a section at an `Index: ` line that stays
 * in the section before, of [formatBefore]: the `Index: ` line, text lines, and then a `diff ` line or the file header
 * that [startsFile] in [formatBefore]. See [Step.opensPendingSection].
 */
private fun isPendingSectionShape(section: ASTNode, formatBefore: SectionFormat): Boolean {
  val lines = section.getChildren(null).filter { it.elementType != TokenType.WHITE_SPACE }
  val first = lines.firstOrNull() ?: return false
  if (first.elementType != PatchTokenTypes.PATH_LINE || first.firstChildNode.elementType != PatchTokenTypes.INDEX_LINE) return false
  val end = lines.drop(1).firstOrNull { !isTextLine(it) } ?: return false
  if (end.elementType != PatchTokenTypes.PATH_LINE) return false
  return when (end.firstChildNode.elementType) {
    PatchTokenTypes.COMMAND -> true
    PatchTokenTypes.FILE_HEADER -> startsFile(end.chars, 0, formatBefore)
    else -> false
  }
}

/** Returns true for a [PatchTokenTypes.TEXT] leaf or the [PatchPathLine] of a diffstat line. It does not go into a [PatchHunk]. */
private fun isTextLine(node: ASTNode): Boolean =
  node.elementType == PatchTokenTypes.TEXT || node.elementType == PatchTokenTypes.PATH_LINE && node.firstChildNode.elementType == PatchTokenTypes.TEXT

/** The nodes of a run of trailing text outside a section: text lines, line breaks and path lines. */
private val TRAILING_TEXT_NODES = TokenSet.create(TokenType.WHITE_SPACE, PatchTokenTypes.TEXT, PatchTokenTypes.PATH_LINE)
