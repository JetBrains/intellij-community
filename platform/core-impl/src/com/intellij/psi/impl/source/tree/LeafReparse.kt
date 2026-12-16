// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.psi.impl.source.tree

import com.intellij.lang.ASTFactory
import com.intellij.lang.ASTNode
import com.intellij.lexer.Lexer
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IReparseableLeafElementType
import org.jetbrains.annotations.ApiStatus

/**
 * Returns the token before [node], or null at the file start.
 * The token is a leaf, or a lazy node that is not parsed. The walk does not parse a lazy node, and it skips a node without text.
 * An [IReparseableLeafElementType] uses it to find the text that its lexer check needs.
 */
fun previousTokenNode(node: ASTNode): ASTNode? {
  var token = TreeUtil.prevLeaf(node, false)
  while (token != null && token.textLength == 0) token = TreeUtil.prevLeaf(token, false)
  return token
}

/** Returns the token after [node], or null at the file end. See [previousTokenNode]. */
fun nextTokenNode(node: ASTNode): ASTNode? {
  var token = TreeUtil.nextLeaf(node, false)
  while (token != null && token.textLength == 0) token = TreeUtil.nextLeaf(token, false)
  return token
}

/**
 * Returns the texts of up to [count] tokens before [leaf], the first token first, or fewer at the file start.
 * The walk uses [previousTokenNode].
 *
 * [tokenNode] gives the node that the lexer reads as one token, for example a doc comment with a tree of its own.
 * [tokenText] gives the text of a token as the lexer reads it.
 * For an unparsed lazy node, it is the text of the last token of the node, for example its closing brace.
 * The walk stops after a token that is not a [LeafElement].
 * The token before such a node is not next to its last token, so the lexer check cannot use it.
 */
fun previousTokenTexts(
  leaf: ASTNode,
  count: Int,
  tokenNode: (ASTNode) -> ASTNode = { it },
  tokenText: (ASTNode) -> CharSequence = { it.chars },
): List<CharSequence> {
  val texts = ArrayList<CharSequence>(count)
  var node = leaf
  while (texts.size < count) {
    val token = previousTokenNode(node)?.let(tokenNode) ?: break
    texts.add(tokenText(token))
    if (token !is LeafElement) break
    node = token
  }
  return texts.asReversed()
}

/**
 * Returns the first [lookahead] chars after [leaf], or fewer at the file end.
 * The text can hold more than one token, because a lexer can read past the next token to find the end of a token,
 * for example `e+5` after `1`.
 * See [previousTokenTexts] for [tokenNode].
 */
fun nextTokenText(leaf: ASTNode, lookahead: Int, tokenNode: (ASTNode) -> ASTNode = { it }): CharSequence {
  val text = StringBuilder()
  var node = leaf
  while (text.length < lookahead) {
    val token = nextTokenNode(node)?.let(tokenNode) ?: break
    val chars = token.chars
    text.append(chars, 0, minOf(chars.length, lookahead - text.length))
    node = token
  }
  return text
}

/**
 * Returns the text of the last token of [token], for an unparsed lazy node that ends with one of [closingBraces].
 * The lexer reads the closing brace of such a node as one token, so the result is this brace.
 * For each other node, the result is the full text.
 * A caller gives it as `tokenText` of [previousTokenTexts], usually only for the node types that end with a brace.
 */
fun closingBraceOrText(token: ASTNode, closingBraces: String): CharSequence {
  val chars = token.chars
  if (chars.isEmpty() || !TreeUtil.isCollapsedChameleon(token)) return chars
  return if (chars[chars.length - 1] in closingBraces) chars.subSequence(chars.length - 1, chars.length) else chars
}

/**
 * Returns a new leaf of the element type of [leaf] with [newText], or null if the new leaf has another class than [leaf].
 * The new leaf holds [newText] as a string, so a caller can give a view of a larger text.
 * See [IReparseableLeafElementType.reparseLeaf].
 */
fun copyLeafWithText(leaf: ASTNode, newText: CharSequence): ASTNode? {
  val newLeaf = ASTFactory.leaf(leaf.elementType, newText.toString())
  return if (newLeaf.javaClass == leaf.javaClass) newLeaf else null
}

/**
 * Returns true if the message of an error element can hold the text of [leaf].
 * A parser can name the current token in its errors, for example `':' expected, got '"b"'`.
 * Such an error is an empty error element just before the token, or an error element around it.
 * Only the nodes that [isSkipped] accepts can be between the empty error element and the token, usually whitespace and comments.
 * The walk does not parse a lazy node.
 */
fun isNamedByError(leaf: ASTNode, isSkipped: (ASTNode) -> Boolean): Boolean {
  var parent = leaf.treeParent
  while (parent != null) {
    if (parent.elementType == TokenType.ERROR_ELEMENT) return true
    parent = parent.treeParent
  }
  var node: ASTNode = leaf
  while (true) {
    ProgressManager.checkCanceled()
    val previous = node.treePrev
    if (previous == null) {
      node = node.treeParent ?: return false
      continue
    }
    var last: ASTNode = previous
    while (!isSkipped(last) && !(last is LazyParseableElement && !last.isParsed)) {
      last = last.lastChildNode ?: break
    }
    if (last.elementType == TokenType.ERROR_ELEMENT) return true
    if (last.textLength > 0 && !isSkipped(last)) return false
    node = last
  }
}

/**
 * Does the common steps of a leaf reparse with a lexer check of the tokens around the leaf.
 * Returns a new leaf with [newText], or null if the platform must reparse a larger node.
 * See [IReparseableLeafElementType.reparseLeaf].
 *
 * The function refuses an empty text and a leaf in a file with more than one language in its view provider.
 * In such a file, the lexer of the language does not read the text of the tree.
 * Then it gives [check] the texts of up to [previousTokenCount] tokens before the leaf and the first [suffixLookahead] chars after it,
 * see [previousTokenTexts] and [nextTokenText].
 * If [check] accepts them, the result is [copyLeafWithText].
 *
 * A [check] is usually [canReplaceToken] with the rules of the language.
 * [suffixLookahead] must hold the chars that the lexer reads to find the end of the new token.
 */
fun reparseLeafWithLexerCheck(
  leaf: ASTNode,
  newText: CharSequence,
  previousTokenCount: Int,
  suffixLookahead: Int,
  tokenNode: (ASTNode) -> ASTNode = { it },
  tokenText: (ASTNode) -> CharSequence = { it.chars },
  check: (previousTokens: List<CharSequence>, suffix: CharSequence) -> Boolean,
): ASTNode? {
  if (newText.isEmpty()) return null
  val file = leaf.psi?.containingFile ?: return null
  if (file.viewProvider.languages.size != 1) return null
  val previousTokens = previousTokenTexts(leaf, previousTokenCount, tokenNode, tokenText)
  val suffix = nextTokenText(leaf, suffixLookahead, tokenNode)
  if (!check(previousTokens, suffix)) return null
  return copyLeafWithText(leaf, newText)
}

/**
 * Checks that [lexer] reads [newText] as one token of [tokenType] after the [previousTokens] and before the text [suffix].
 * This is the check of [com.intellij.platform.syntax.util.lexer.canReplaceToken] for a lexer of the PSI API.
 * See that function for the condition on the lexer and for the parameters.
 * The two lexer APIs have no common type, so each has its own copy of this loop.
 */
fun canReplaceToken(
  lexer: Lexer,
  tokenType: IElementType,
  previousTokens: List<CharSequence>,
  newText: CharSequence,
  suffix: CharSequence,
): Boolean {
  if (newText.isEmpty()) return false
  val text = StringBuilder()
  val previousStarts = IntArray(previousTokens.size)
  for ((index, token) in previousTokens.withIndex()) {
    previousStarts[index] = text.length
    text.append(token)
  }
  val start = text.length
  val end = start + newText.length
  text.append(newText).append(suffix)
  lexer.start(text)
  while (true) {
    val type = lexer.tokenType ?: return false
    val tokenStart = lexer.tokenStart
    val tokenEnd = lexer.tokenEnd
    if (tokenStart > start) return false
    if (previousStarts.any { tokenStart < it && tokenEnd > it }) return false
    if (tokenStart == start) return type === tokenType && tokenEnd == end
    lexer.advance()
  }
}

/**
 * Checks that [lexer] reads the text of [node], with [newText] in place of [leaf], as the leaves of [node] up to the leaf,
 * and [newText] as one token of the type of [leaf].
 * The check compares the type and the end of each token with the leaf of the tree.
 * It skips the comparison for a leaf that [skip] accepts, for example a whitespace leaf whose type differs from the token type of the lexer.
 * The lexer reads one token for each leaf, also for a skipped leaf.
 *
 * Use this check for a lexer with a state, when the lexer starts in its initial state at the start of [node].
 * The check also lexes the first [suffixLookahead] chars after [node], over the next tokens, see [nextTokenText].
 * So it finds a new text that merges with the next token, for example an identifier `r` before a string `'a'` in Python.
 * The check compares no token after the leaf. So the tokens after the leaf must not depend on the text of the leaf.
 * The cost of the check grows with the length of [node], so take the smallest such node.
 */
@JvmOverloads
fun canReplaceLeafInNode(
  lexer: Lexer,
  node: ASTNode,
  leaf: ASTNode,
  newText: CharSequence,
  suffixLookahead: Int = 64,
  skip: (ASTNode) -> Boolean = { false },
): Boolean {
  if (newText.isEmpty()) return false
  val nodeStart = node.startOffset
  val leafStart = leaf.startOffset - nodeStart
  val text = StringBuilder(node.textLength + newText.length + suffixLookahead)
    .append(StringUtil.replaceSubSequence(node.chars, leafStart, leafStart + leaf.textLength, newText))
    .append(nextTokenText(node, suffixLookahead))
  lexer.start(text)
  var current = TreeUtil.findFirstLeaf(node)
  while (current != null) {
    if (current === leaf) {
      return lexer.tokenType === leaf.elementType && lexer.tokenStart == leafStart && lexer.tokenEnd == leafStart + newText.length
    }
    if (!skip(current)) {
      if (lexer.tokenType !== current.elementType) return false
      if (lexer.tokenEnd != current.startOffset - nodeStart + current.textLength) return false
    }
    current = TreeUtil.nextLeaf(current)
    lexer.advance()
  }
  return false
}
