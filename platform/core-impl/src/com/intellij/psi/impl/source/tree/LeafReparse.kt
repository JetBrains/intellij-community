// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.psi.impl.source.tree

import com.intellij.lang.ASTFactory
import com.intellij.lang.ASTNode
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
 * Returns the first [lookahead] chars of the token after [leaf], or an empty text at the file end.
 * See [previousTokenTexts] for [tokenNode].
 */
fun nextTokenText(leaf: ASTNode, lookahead: Int, tokenNode: (ASTNode) -> ASTNode = { it }): CharSequence {
  val chars = nextTokenNode(leaf)?.let(tokenNode)?.chars ?: return ""
  return if (chars.length > lookahead) chars.subSequence(0, lookahead) else chars
}

/**
 * Returns a new leaf of the element type of [leaf] with [newText], or null if the new leaf has another class than [leaf].
 * The new leaf holds a copy of [newText], because the new text can be a view of the document,
 * and the leaf must not keep the document text reachable.
 * See [IReparseableLeafElementType.reparseLeaf].
 */
fun copyLeafWithText(leaf: ASTNode, newText: CharSequence): ASTNode? {
  val newLeaf = ASTFactory.leaf(leaf.elementType, newText.toString())
  return if (newLeaf.javaClass == leaf.javaClass) newLeaf else null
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
 * A [check] is usually `canReplaceToken` of the syntax library with the rules of the language.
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
