// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.psi.impl

import com.intellij.lang.ASTNode
import com.intellij.lang.FileASTNode
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.Key
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.tree.IReparseableChildrenElementType
import org.jetbrains.annotations.ApiStatus
import java.lang.ref.WeakReference

private val LOG = Logger.getInstance(BlockSupportImpl::class.java)

/**
 * A node before the last range reparse of the file, kept on the file node.
 * The next commit looks up the leaf at the start of its change by a walk from this node, see [findLeafNearHint].
 * Only a range reparse sets it, so a file with no [IReparseableChildrenElementType] node looks up its leaves from the file node.
 */
private val LEAF_LOOKUP_HINT = Key.create<WeakReference<ASTNode>>("BlockSupportImpl.LEAF_LOOKUP_HINT")

/** The maximum count of nodes that [findLeafNearHint] walks before it gives up. */
private const val LEAF_LOOKUP_HINT_STEPS = 1024

/** The leaf at the start and the leaf at the end of a change, see [findChangedLeaves]. */
internal class ChangedLeaves(@JvmField val start: ASTNode?, @JvmField val end: ASTNode?)

/**
 * Returns the leaves of [fileNode] at the file offsets [startOffset] and [endOffset], the same leaves as [ASTNode.findLeafElementAt] gives.
 * A file with a lookup hint finds the start leaf by a walk from the hint, and the end leaf by a walk from the start leaf.
 * A file with no hint looks up both leaves from the file node.
 * In unit tests, a leaf of a walk that differs from the lookup from the file node logs an error, and the lookup wins.
 */
internal fun findChangedLeaves(fileNode: FileASTNode, startOffset: Int, endOffset: Int): ChangedLeaves {
  val leafAtStart = findLeafNearHint(fileNode, startOffset)
                    ?: return ChangedLeaves(fileNode.findLeafElementAt(startOffset), fileNode.findLeafElementAt(endOffset))
  val leafAtEnd = findLeafAtOrAfter(leafAtStart, leafAtStart.startOffset, endOffset, Int.MAX_VALUE)
  if (!RangeReparseVerifier.isEnabled()) {
    return ChangedLeaves(leafAtStart, leafAtEnd)
  }
  if (leafAtStart !== fileNode.findLeafElementAt(startOffset)) {
    LOG.error("The walk from the lookup hint finds another start leaf: $leafAtStart at $startOffset")
    return ChangedLeaves(fileNode.findLeafElementAt(startOffset), fileNode.findLeafElementAt(endOffset))
  }
  if (leafAtEnd !== fileNode.findLeafElementAt(endOffset)) {
    LOG.error("The walk from the start leaf finds another end leaf: $leafAtEnd at $endOffset")
    return ChangedLeaves(leafAtStart, fileNode.findLeafElementAt(endOffset))
  }
  return ChangedLeaves(leafAtStart, leafAtEnd)
}

/**
 * Keeps a weak reference to the node before [firstReplaced] on the file node, or to its parent if it is the first child.
 * The merge does not replace this node, so the next commit can start its leaf lookup there.
 * [firstReplaced] is the first old child of a range reparse.
 */
internal fun rememberLeafLookupHint(fileNode: FileASTNode, firstReplaced: ASTNode) {
  val hint = firstReplaced.treePrev ?: firstReplaced.treeParent
  fileNode.putUserData(LEAF_LOOKUP_HINT, hint?.let { WeakReference(it) })
}

/**
 * Returns the leaf at the file offset [offset] by a walk from the node of [LEAF_LOOKUP_HINT].
 * Returns `null` if the file node has no hint, the hint is no longer in the tree, or the walk takes more than
 * [LEAF_LOOKUP_HINT_STEPS] nodes. A `null` result does not mean that the file has no leaf at [offset].
 * Typing changes the text near the last change, so the walk is short. A lookup from the file node walks the children of
 * each ancestor from one end, which is long in a node with many children.
 */
private fun findLeafNearHint(fileNode: FileASTNode, offset: Int): ASTNode? {
  val hint = fileNode.getUserData(LEAF_LOOKUP_HINT)?.get() ?: return null
  var root: ASTNode = hint
  while (true) {
    root = root.treeParent ?: break
  }
  if (root !== fileNode) {
    return null
  }
  val hintStart = hint.startOffset
  return if (hintStart <= offset) findLeafAtOrAfter(hint, hintStart, offset, LEAF_LOOKUP_HINT_STEPS)
  else findLeafBefore(hint, hintStart, offset, LEAF_LOOKUP_HINT_STEPS)
}

/**
 * Returns the leaf at the file offset [offset], the same leaf as [ASTNode.findLeafElementAt] of the file node gives.
 * The walk starts at the leaf [from] at the file offset [fromStart].
 * It goes forward over the siblings, and it goes up at the end of each level.
 * It goes down only into the node that holds [offset].
 * So for a short change it does not walk the children before the change, which a lookup from the file node does in each ancestor.
 *
 * @param offset a file offset at or after [fromStart]
 */
private fun findLeafAtOrAfter(from: ASTNode, fromStart: Int, offset: Int, maxSteps: Int): ASTNode? {
  var node = from
  var start = fromStart
  for (step in 0 until maxSteps) {
    val length = node.textLength
    if (start + length > offset) {
      return if (node is LeafElement) node else node.findLeafElementAt(offset - start)
    }
    start += length
    var next = node.treeNext
    while (next == null) {
      node = node.treeParent ?: return null
      next = node.treeNext
    }
    node = next
  }
  return null
}

/**
 * Returns the leaf at the file offset [offset], the same leaf as [ASTNode.findLeafElementAt] of the file node gives.
 * The walk is the mirror of [findLeafAtOrAfter]: it goes back over the siblings of [from], and goes up at the start of each level.
 * Returns `null` if the walk takes more than [maxSteps] nodes.
 *
 * @param offset a file offset before [fromStart]
 */
private fun findLeafBefore(from: ASTNode, fromStart: Int, offset: Int, maxSteps: Int): ASTNode? {
  var node = from
  var start = fromStart
  for (step in 0 until maxSteps) {
    var prev = node.treePrev
    while (prev == null) {
      node = node.treeParent ?: return null
      prev = node.treePrev
    }
    node = prev
    start -= node.textLength
    if (start <= offset) {
      return if (node is LeafElement) node else node.findLeafElementAt(offset - start)
    }
  }
  return null
}
