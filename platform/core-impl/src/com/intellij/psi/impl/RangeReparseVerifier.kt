// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.lang.ASTNode
import com.intellij.lang.FileASTNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.TokenType
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.impl.source.tree.SharedImplUtil
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IReparseableChildrenElementType
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.util.BitSet
import kotlin.math.min

/**
 * The checks of a range reparse of [IReparseableChildrenElementType] against a full parse and against the parser of the type.
 * In unit tests, [RangeReparser] compares each accepted range reparse with a full parse of the new text, see [verify].
 * [RangeReparseSampling] replays a sample of the range reparses in production with the same comparison.
 * The parser tests run [checkSafePoints] on each container of their test data.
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
    val actual = mergedChildren(reparsed)
    if (freshNode != null && expected != null && sameChildren(expected, actual)) {
      val problem = checkSafePoints(freshNode)
      if (problem != null) {
        LOG.error(problem)
      }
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
  internal fun textOf(nodes: List<ASTNode>): String {
    val text = StringBuilder()
    for (node in nodes) {
      text.append(node.chars)
    }
    return text.toString()
  }

  /** The siblings from [first] up to [end], without [end]. A `null` end takes up to the last sibling. */
  internal fun children(first: ASTNode?, end: ASTNode?): List<ASTNode> {
    val result = ArrayList<ASTNode>()
    var child = first
    while (child != null && child !== end) {
      result.add(child)
      child = child.treeNext
    }
    return result
  }

  /**
   * The children of the node of [reparsed] after the merge of the range.
   * These are the old children before the range, the new children of the fragment, and the old children after the range.
   */
  internal fun mergedChildren(reparsed: NodeReparse.RangeReplaced): List<ASTNode> {
    val result = ArrayList(children(reparsed.oldNode.firstChildNode, reparsed.firstOldChild))
    val firstNew = reparsed.firstNewChild
    if (firstNew != null) {
      result.addAll(children(firstNew, checkNotNull(reparsed.lastNewChild).treeNext))
    }
    result.addAll(children(reparsed.lastOldChild.treeNext, null))
    return result
  }

  /** True if the lists have the same size and [sameTree] holds at each index. */
  internal fun sameChildren(expected: List<ASTNode>, actual: List<ASTNode>): Boolean {
    if (expected.size != actual.size) {
      return false
    }
    for (i in expected.indices) {
      ProgressManager.checkCanceled()
      if (!sameTree(expected[i], actual[i])) {
        return false
      }
    }
    return true
  }

  /** The index of the first pair of [expected] and [actual] that differ by [sameTree], or the shorter size. */
  internal fun firstDifference(expected: List<ASTNode>, actual: List<ASTNode>): Int {
    val size = min(expected.size, actual.size)
    for (i in 0 until size) {
      if (!sameTree(expected[i], actual[i])) {
        return i
      }
    }
    return size
  }

  /** The tree dumps of [nodes] with their texts, one after the other. */
  internal fun dump(nodes: List<ASTNode>): String {
    val result = StringBuilder()
    for (child in nodes) {
      result.append(DebugUtil.treeToString(child, true))
    }
    return result.toString()
  }

  /** The element types of [nodes], one per line. */
  internal fun typesOf(nodes: List<ASTNode>): String {
    val result = StringBuilder()
    for (child in nodes) {
      result.append(child.elementType).append('\n')
    }
    return result.toString()
  }

  /** Returns the node of [type] at [start] with the length [length] in the tree of [root], or null. */
  internal fun findNodeAt(root: ASTNode, start: Int, length: Int, type: IElementType): ASTNode? {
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
   * The walk checks the cancellation at each child, because a pending write action cancels the read action of a replay.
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
      ProgressManager.checkCanceled()
      if (!sameTree(childA, childB)) {
        return false
      }
      childA = childA.treeNext
      childB = childB.treeNext
    }
    return childA == null && childB == null
  }

  /**
   * Checks the safe points of [container], a node of [IReparseableChildrenElementType] in the tree of a full parse, against its parser.
   * It parses the text from the first old safe point up to the last one, as [IReparseableChildrenElementType.reparseChildren] does for a range.
   * The stop of that parse records each safe point that the parser declares. The check finds two problems:
   * - The children of the parse differ from the children of [container]. The type parses a range with another rule than the full parse.
   * - [IReparseableChildrenElementType.isSafePoint] says yes for a child where the parser declares no safe point.
   *   A range reparse that ends at that child gives a wrong tree.
   *
   * The unit test oracle runs it on the node of each accepted range reparse.
   * The parser tests and a test of a language run it on each container of a new parse.
   *
   * @return a description of the first problem, or null when the type agrees with the parser, or the type refuses the parse
   */
  @JvmStatic
  @VisibleForTesting
  fun checkSafePoints(container: ASTNode): String? {
    if (container !is CompositeElement) {
      return null
    }
    val type = container.elementType as? IReparseableChildrenElementType ?: return null
    var first: ASTNode? = null
    var last: ASTNode? = null
    var child: ASTNode? = container.firstChildNode
    while (child != null) {
      if (isCut(type, container, child)) {
        if (first == null) {
          first = child
        }
        last = child
      }
      child = child.treeNext
    }
    if (first == null || last == null || first === last) {
      return null
    }
    val containerStart = container.startOffset
    val start = first.startOffset - containerStart
    val end = last.startOffset + last.textLength - containerStart
    val stop = RecordingStop(last, last.startOffset - containerStart - start)
    val fragment = type.reparseChildren(container, first, container.chars.subSequence(start, end), stop)
    if (fragment == null || stop.getCutChild() == null) {
      return null
    }
    if (fragment.treeParent == null) {
      BlockSupportImpl.addToDummyHolder(fragment, container, SharedImplUtil.getManagerByTree(container),
                                        SharedImplUtil.findCharTableByTree(container))
    }
    val expected = children(first, last)
    val actual = children(fragment.firstChildNode, null)
    if (!sameChildren(expected, actual)) {
      return "The parse of the children of $type from ${first.elementType} to ${last.elementType}" +
             " differs from the full parse\n--- the full parse\n${dump(expected)}--- the parse of the range\n${dump(actual)}"
    }
    for (item in expected) {
      if (item !== first && isOldSafePoint(type, container, item) && !stop.isDeclaredAt(firstTokenOffset(item) - containerStart - start)) {
        return "isSafePoint of $type says yes for ${item.elementType} at ${item.startOffset}" +
               ", and the parser declares no safe point there\n--- the children\n${dump(expected)}"
      }
    }
    return null
  }

  /**
   * The start offset of the first token of [node].
   * That token is the first leaf after the leading whitespace, the comments, a doc comment node and the empty nodes.
   * The parser declares a safe point at that token. Returns the start of [node] when it has no such token.
   */
  private fun firstTokenOffset(node: ASTNode): Int {
    var current = node
    while (current is CompositeElement) {
      var child: ASTNode? = current.firstChildNode
      while (child != null && (child.textLength == 0 || TreeUtil.isWhitespaceOrComment(child))) {
        child = child.treeNext
      }
      if (child == null) {
        return node.startOffset
      }
      current = child
    }
    return current.startOffset
  }

  /** The stop of [checkSafePoints]: it records each safe point that the parser declares, and it stops at [stopOffset]. */
  private class RecordingStop(private val last: ASTNode, private val stopOffset: Int) : ChildrenReparseStop {
    private val declared = BitSet()
    private var cut: ASTNode? = null

    override fun isStopAt(offset: Int): Boolean {
      declared.set(offset)
      if (cut == null && offset == stopOffset) {
        cut = last
        return true
      }
      return false
    }

    fun isDeclaredAt(offset: Int): Boolean = offset >= 0 && declared.get(offset)

    override fun getCutChild(): ASTNode? = cut
  }
}
