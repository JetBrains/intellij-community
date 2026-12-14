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
 * Returns a new leaf of the element type of [leaf] with [newText], or null if the new leaf has another class than [leaf].
 * The new leaf holds a copy of [newText], because the new text can be a view of the document,
 * and the leaf must not keep the document text reachable.
 * See [IReparseableLeafElementType.reparseLeaf].
 */
fun copyLeafWithText(leaf: ASTNode, newText: CharSequence): ASTNode? {
  val newLeaf = ASTFactory.leaf(leaf.elementType, newText.toString())
  return if (newLeaf.javaClass == leaf.javaClass) newLeaf else null
}
