// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.lang.ASTNode
import com.intellij.lang.FileASTNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.TokenType
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IReparseableChildrenElementType
import org.jetbrains.annotations.ApiStatus
import kotlin.math.min

/**
 * The check of a range reparse of [IReparseableChildrenElementType] against a full parse.
 * In unit tests, [RangeReparser] compares each accepted range reparse with a full parse of the new text, see [verify].
 */
@ApiStatus.Internal
object RangeReparseVerifier {
  private val LOG = Logger.getInstance(BlockSupportImpl::class.java)

  /**
   * Returns true if each accepted range reparse is compared with a full parse of the new text, see [verify].
   * The system property `idea.reparse.children.verify` sets it. Without the property, it is on in unit tests and off in performance tests.
   * The method reads the property and the application at each call.
   * A value kept when the class loads was false for the whole JVM when the class loaded before the test application.
   */
  @JvmStatic
  fun isEnabled(): Boolean {
    val property = System.getProperty("idea.reparse.children.verify")
    if (property != null) {
      return property.toBoolean()
    }
    val application = ApplicationManager.getApplication()
    return application != null && application.isUnitTestMode && !java.lang.Boolean.getBoolean("idea.performance.tests")
  }

  /**
   * Compares the children of [node] after the merge of [reparsed] with the children of the same node in a full parse of the new text.
   * A difference means that the range reparse of the type gives a wrong tree. Then the method logs an error with both trees and returns false,
   * and the caller falls back to the node reparse.
   * When the old tree already differs from a parse of the old text, the old tree is the cause. Then the method only logs a warning.
   * When the old tree differs from the last committed text, the merge cannot give the new text.
   * Then the method logs a warning and returns false.
   */
  internal fun verify(
    file: PsiFileImpl,
    oldFileNode: FileASTNode,
    newFileText: CharSequence,
    lengthShift: Int,
    node: ASTNode,
    reparsed: NodeReparse.RangeReplaced,
  ): Boolean {
    val type = node.elementType
    val newLength = node.textLength + lengthShift
    val freshRoot = BlockSupportImpl.parseFileCopy(file, oldFileNode, newFileText)
    val freshNode = findNodeAt(freshRoot, node.startOffset, newLength, type)
    val expected = if (freshNode == null) null else children(freshNode.firstChildNode, null)
    val actual = ArrayList(children(node.firstChildNode, reparsed.firstOldChild))
    val firstNew = reparsed.firstNewChild
    if (firstNew != null) {
      actual.addAll(children(firstNew, checkNotNull(reparsed.lastNewChild).treeNext))
    }
    actual.addAll(children(reparsed.lastOldChild.treeNext, null))
    if (freshNode != null && expected != null && sameChildren(expected, actual)) {
      return true
    }
    // The old children outside the range keep their text. When the old tree differs from the last committed text, they differ from the new text.
    val start = node.startOffset
    if (!textOf(actual).contentEquals(newFileText.subSequence(start, min(start + newLength, newFileText.length)))) {
      LOG.warn("The range reparse of $type is refused: the old tree differs from the last committed text")
      return false
    }
    val oldText = oldFileNode.chars
    val oldFreshRoot = BlockSupportImpl.parseFileCopy(file, oldFileNode, oldText)
    val oldFreshNode = findNodeAt(oldFreshRoot, node.startOffset, node.textLength, type)
    if (oldFreshNode == null || !sameChildren(children(oldFreshNode.firstChildNode, null), children(node.firstChildNode, null))) {
      LOG.warn("The range reparse of $type is not verified: the old tree differs from a parse of its text")
      return true
    }
    LOG.error("The range reparse of $type gives a tree that differs from a full parse",
              Attachment("expected.txt", if (expected == null) "no node of $type at ${node.startOffset} with the length $newLength"
                                         else dump(expected)),
              Attachment("actual.txt", dump(actual)),
              Attachment("newText.txt", newFileText.toString()),
              Attachment("oldText.txt", oldText.toString()))
    return false
  }

  /** The text of [nodes], one after the other. */
  private fun textOf(nodes: List<ASTNode>): String {
    val text = StringBuilder()
    for (node in nodes) {
      text.append(node.chars)
    }
    return text.toString()
  }

  /** The siblings from [first] up to [end], without [end]. A `null` end takes up to the last sibling. */
  private fun children(first: ASTNode?, end: ASTNode?): List<ASTNode> {
    val result = ArrayList<ASTNode>()
    var child = first
    while (child != null && child !== end) {
      result.add(child)
      child = child.treeNext
    }
    return result
  }

  /** True if the lists have the same size and [sameTree] holds at each index. */
  private fun sameChildren(expected: List<ASTNode>, actual: List<ASTNode>): Boolean {
    if (expected.size != actual.size) {
      return false
    }
    for (i in expected.indices) {
      if (!sameTree(expected[i], actual[i])) {
        return false
      }
    }
    return true
  }

  /** The tree dumps of [nodes] with their texts, one after the other. */
  private fun dump(nodes: List<ASTNode>): String {
    val result = StringBuilder()
    for (child in nodes) {
      result.append(DebugUtil.treeToString(child, true))
    }
    return result.toString()
  }

  /** Returns the node of [type] at [start] with the length [length] in the tree of [root], or null. */
  private fun findNodeAt(root: ASTNode, start: Int, length: Int, type: IElementType): ASTNode? {
    if (root.elementType === type && root.startOffset == start && root.textLength == length) {
      return root
    }
    var node: ASTNode? = root.findLeafElementAt(start)
    while (node != null && node !== root) {
      if (node.elementType === type && node.startOffset == start && node.textLength == length) {
        return node
      }
      node = node.treeParent
    }
    return null
  }

  /**
   * Returns true if [a] and [b] have the same types, the same texts of their leaves and the same error messages.
   * A lazy node that is not parsed compares by its text.
   */
  private fun sameTree(a: ASTNode, b: ASTNode): Boolean {
    if (a.elementType !== b.elementType || a.textLength != b.textLength) {
      return false
    }
    if (a !is CompositeElement || b !is CompositeElement || isUnparsedLazy(a) || isUnparsedLazy(b)) {
      return StringUtil.equals(a.chars, b.chars)
    }
    if (a.elementType === TokenType.ERROR_ELEMENT &&
        (a.psi as PsiErrorElement).errorDescription != (b.psi as PsiErrorElement).errorDescription) {
      return false
    }
    var childA: ASTNode? = a.firstChildNode
    var childB: ASTNode? = b.firstChildNode
    while (childA != null && childB != null) {
      if (!sameTree(childA, childB)) {
        return false
      }
      childA = childA.treeNext
      childB = childB.treeNext
    }
    return childA == null && childB == null
  }
}
