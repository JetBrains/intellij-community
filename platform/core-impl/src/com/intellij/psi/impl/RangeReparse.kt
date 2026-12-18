// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.psi.impl

import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.lang.ASTNode
import com.intellij.lang.FileASTNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiCodeFragment
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.ASTChildRangeStructure
import com.intellij.psi.impl.source.tree.ASTShallowComparator
import com.intellij.psi.impl.source.tree.ASTStructure
import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.text.BlockSupport
import com.intellij.psi.tree.CustomLanguageASTComparator
import com.intellij.psi.tree.IReparseableChildrenElementType
import com.intellij.psi.util.PsiUtilCore
import com.intellij.util.diff.DiffTree
import com.intellij.util.diff.DiffTreeChangeBuilder
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val LOG = Logger.getInstance(BlockSupportImpl::class.java)

/**
 * The maximum count of children that a range reparse walks to find an old safe point before or after a change.
 * Each answer of [IReparseableChildrenElementType.isSafePoint] can walk the siblings, for example to find an error before the child.
 * In a container with no safe point near the change, an unbounded walk makes each keystroke cost the square of the child count.
 * When the walk passes this limit, the range reparse refuses the change, and the node reparse runs.
 */
@VisibleForTesting
const val SAFE_POINT_WALK_LIMIT: Int = 64

/**
 * The minimum text length of a node whose range reparse stops at a range of more than half of the node.
 * A node reparse of a smaller node is cheap, so its range reparse continues.
 */
private const val LARGE_NODE_LENGTH = 4096

/**
 * The limit of the change of the child count of a parent, after which [DiffTree] replaces the parent.
 * The merge of a range logs a replace of the range as a delete of each old child and an insert of each new child.
 * Each delete and each insert has its own events.
 * So a range reparse refuses a range when three conditions are true. The range holds more old children than this limit.
 * The range holds more than half of the children of its node. The change of its child count is above this limit.
 * Then the node reparse of that node logs one replace.
 */
private const val DIFF_TREE_CHILD_COUNT_CHANGE_LIMIT = 20

/**
 * The range reparse of [IReparseableChildrenElementType] for one commit of [file].
 * [BlockSupportImpl.reparseIncrementally] asks it at each node of that type on the walk from the changed leaves, before the node reparse of the node.
 *
 * @param verify false turns the unit test oracle of a range reparse off, see [isVerified]
 */
internal class RangeReparser(
  private val file: PsiFileImpl,
  private val oldFileNode: FileASTNode,
  private val newFileText: CharSequence,
  verify: Boolean,
) {
  private val lengthShift = newFileText.length - oldFileNode.textLength
  private val baseLanguage = file.viewProvider.baseLanguage
  private val charTable = oldFileNode.charTable
  private val verify = verify && RangeReparseVerifier.isEnabled()

  /**
   * Reparses the children of [node], whose type is [IReparseableChildrenElementType], between two old safe points.
   * The range starts at the old safe point at or before the change.
   * When an empty child is before that safe point, with only trivia between them, the range starts at the safe point before the empty child.
   * The range ends at the first old safe point at or after the end of the change.
   * That safe point must not start with whitespace or a comment, see [isCut].
   * The parse gets the text up to the end of that old safe point, and it must stop at that safe point, see [StopAtOldSafePoint].
   * Otherwise, the method gives `null`.
   * The walks to both safe points pass at most [SAFE_POINT_WALK_LIMIT] children. A longer walk also gives `null`.
   * The new children replace the old children of the range.
   * In a node of [LARGE_NODE_LENGTH] or more, a range of more than half of the node gives `null`.
   * Then the node reparse replaces the node in one change.
   *
   * @param reparseable  the type of [node]
   * @param leafAtStart  the leaf that holds the char before the change
   * @param leafAtEnd    the leaf that holds the char after the change
   * @param changedStartOffset the old offset of the first changed char
   * @param changedEnd   the old offset of the first char after the change
   * @return `null` means "try the node reparse of the same node".
   *         [NodeReparse.Stop] means "reparsing failed, stop trying to reparse".
   *         Another value holds the old children of the range and the new children of the fragment.
   */
  fun reparseChildren(
    node: ASTNode,
    reparseable: IReparseableChildrenElementType,
    leafAtStart: ASTNode,
    leafAtEnd: ASTNode,
    changedStartOffset: Int,
    changedEnd: Int,
  ): NodeReparse? {
    try {
      return doReparseChildren(node, reparseable, findChildOf(node, leafAtStart), findChildOf(node, leafAtEnd), changedStartOffset, changedEnd)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      // A failure of the type costs the range reparse of this change, not the commit. The node reparse of the same node runs next.
      LOG.error(PluginException.createByClass("The range reparse of ${node.elementType} failed", e, reparseable.javaClass))
      return null
    }
  }

  private fun doReparseChildren(
    node: ASTNode,
    reparseable: IReparseableChildrenElementType,
    firstChanged: ASTNode,
    lastChanged: ASTNode,
    changedStartOffset: Int,
    changedEnd: Int,
  ): NodeReparse? {
    // A range reparse of a container below can find a deep tree and mark the file. Then the node reparse replaces a whole node.
    if (BlockSupport.isTooDeep(file)) {
      return null
    }
    val elementType = node.elementType
    if (!baseLanguage.isKindOf(elementType.language) && TreeUtil.containsOuterLanguageElements(node)) {
      return null
    }

    // An empty child before the safe point can be an error of the item before it, and its message can show the changed token.
    // So the range starts at that item.
    // A change before the first item, after the opening token or the trivia of the node, has no changed item.
    var safePoint = safePointAtOrBefore(reparseable, node, firstChanged)
    while (safePoint != null && safePoint !== node && hasEmptyChildBefore(safePoint)) {
      safePoint = safePointAtOrBefore(reparseable, node, safePoint.treePrev)
    }
    if (safePoint === node) {
      // No old safe point is near the change, so the range would be long. The node reparse costs less.
      return null
    }
    val first: ASTNode
    if (safePoint == null) {
      // No safe point is before the change, so the range starts at the start of the node, where the parser state is clean by construction.
      // The type sees that the text starts at the first child, and it skips the opening token of the node.
      first = node.firstChildNode
      // A change of the opening token changes the node itself, not its children. The leaf before a change at the start of the node is that token.
      if (!TreeUtil.isWhitespaceOrComment(first) && changedStartOffset < first.startOffset + first.textLength) {
        return null
      }
    }
    else {
      first = safePoint
    }

    val start = first.startOffset
    val nodeEnd = node.startOffset + node.textLength
    if (nodeEnd + lengthShift > newFileText.length) {
      BlockSupportImpl.reportInconsistentLength(file, newFileText, node, start, nodeEnd + lengthShift)
      return NodeReparse.Stop
    }
    val stop = StopAtOldSafePoint(reparseable, node, first, lastChanged, start, changedEnd, lengthShift)
    val windowEnd = stop.windowEnd()
    if (windowEnd < 0) {
      return null
    }
    val fragment = parseRange(node, reparseable, first, start, windowEnd, stop) ?: return null
    // The builder marks the file and the first child of the fragment when the fragment is too deep, see PsiBuilderImpl.buildTree.
    // DiffTree must not walk a too deep tree, so the node reparse of the same node runs, and the merge replaces that node whole.
    if (BlockSupport.isTooDeep(file) || BlockSupport.isTooDeep(fragment.firstChildNode)) {
      return null
    }
    val cut = checkNotNull(stop.getCutChild())
    if (node.textLength >= LARGE_NODE_LENGTH && cut.startOffset - start > node.textLength / 2) {
      return null
    }
    if (replacesMostChildren(node, first, cut, fragment)) {
      return null
    }
    val reparsed = NodeReparse.RangeReplaced(node, fragment, first, cut.treePrev, fragment.firstChildNode, fragment.lastChildNode)
    if (isVerified() && !RangeReparseVerifier.verify(file, oldFileNode, newFileText, lengthShift, node, reparsed)) {
      return null
    }
    return reparsed
  }

  /**
   * Parses the new text of the range from [start] up to the old offset [oldEnd] with [stop].
   *
   * @return the fragment up to the stop, or null when the parser did not stop or the type refuses
   */
  private fun parseRange(
    node: ASTNode,
    reparseable: IReparseableChildrenElementType,
    first: ASTNode,
    start: Int,
    oldEnd: Int,
    stop: StopAtOldSafePoint,
  ): ASTNode? {
    val end = oldEnd + lengthShift
    if (end <= start) {
      return null
    }
    val newText = newFileText.subSequence(start, end)
    val fragment = reparseable.reparseChildren(node, first, newText, stop)
    val cut = stop.getCutChild()
    if (fragment == null || cut == null) {
      return null
    }
    if (fragment.treeParent == null) {
      BlockSupportImpl.addToDummyHolder(fragment, node, file.manager, charTable)
    }
    val stopOffset = cut.startOffset + lengthShift - start
    if (fragment.textLength != stopOffset) {
      val details = if (ApplicationManager.getApplication().isInternal) {
        "text=" + newText.subSequence(0, min(stopOffset, newText.length)) + "; treeText=" + fragment.text + ";"
      }
      else {
        ""
      }
      LOG.error("Inconsistent range reparse: " + details + " type=" + node.elementType)
      return null
    }
    return fragment
  }

  /** True if each accepted range reparse is compared with a full parse. On in unit tests, off in performance tests and in production. */
  private fun isVerified(): Boolean = verify && file !is PsiCodeFragment
}

/** Returns the direct child of [parent] that holds [descendant]. */
private fun findChildOf(parent: ASTNode, descendant: ASTNode): ASTNode {
  var child = descendant
  while (true) {
    val childParent = checkNotNull(child.treeParent) { "$descendant is not in $parent" }
    if (childParent === parent) {
      return child
    }
    child = childParent
  }
}

/**
 * True if the merge of the range from [first] up to [cut] replaces the range, and the range holds most children of [node].
 * See [DIFF_TREE_CHILD_COUNT_CHANGE_LIMIT].
 */
private fun replacesMostChildren(node: ASTNode, first: ASTNode, cut: ASTNode, fragment: ASTNode): Boolean {
  val oldCount = countChildren(first, cut)
  if (oldCount <= DIFF_TREE_CHILD_COUNT_CHANGE_LIMIT ||
      abs(countChildren(fragment.firstChildNode, null) - oldCount) <= DIFF_TREE_CHILD_COUNT_CHANGE_LIMIT) {
    return false
  }
  return 2 * oldCount > countChildren(node.firstChildNode, null)
}

/** The count of the siblings from [first] up to [end], without [end]. A `null` end counts up to the last sibling. */
private fun countChildren(first: ASTNode?, end: ASTNode?): Int {
  var count = 0
  var child = first
  while (child != null && child !== end) {
    count++
    child = child.treeNext
  }
  return count
}

/** Returns true if an empty child is before [child], with only whitespace, comments and empty children between them. */
private fun hasEmptyChildBefore(child: ASTNode): Boolean {
  var prev = child.treePrev
  while (prev != null) {
    if (prev.textLength == 0) {
      return true
    }
    if (!TreeUtil.isWhitespaceOrComment(prev)) {
      return false
    }
    prev = prev.treePrev
  }
  return false
}

internal fun isUnparsedLazy(node: ASTNode): Boolean = node is LazyParseableElement && !node.isParsed

/**
 * Returns true if the first leaf of [item] that has a text is a whitespace or a comment.
 * A binder of the parser can put the whitespace and the comments before an item into the item.
 */
private fun startsWithTrivia(item: ASTNode): Boolean {
  if (item !is CompositeElement || isUnparsedLazy(item)) {
    return false
  }
  val end = item.startOffset + item.textLength
  var leaf = TreeUtil.findFirstLeaf(item, false)
  while (leaf != null && leaf.startOffset < end && leaf.textLength == 0) {
    leaf = TreeUtil.nextLeaf(leaf)
  }
  return leaf != null && leaf.startOffset < end && TreeUtil.isWhitespaceOrComment(leaf)
}

/**
 * Returns true if the range reparse can end at the old child [child].
 * Then the child is an old safe point, and it does not start with whitespace or a comment.
 * The parser declares a safe point after the whitespace and the comments.
 * But the range of the old children ends at the start of the child.
 * So at a child that starts with a comment, the fragment and the child after the range both hold that comment.
 */
internal fun isCut(type: IReparseableChildrenElementType, container: ASTNode, child: ASTNode): Boolean =
  isOldSafePoint(type, container, child) && !startsWithTrivia(child)

/**
 * Returns true if [child] is an old safe point of [container].
 * An old safe point is a child with a text, no whitespace and no comment.
 * An item of the container starts there by [IReparseableChildrenElementType.isSafePoint].
 */
internal fun isOldSafePoint(type: IReparseableChildrenElementType, container: ASTNode, child: ASTNode): Boolean =
  child.textLength > 0 && !TreeUtil.isWhitespaceOrComment(child) && type.isSafePoint(container, child)

/**
 * Returns [child] or the nearest child before it that is an old safe point of [container].
 * Returns null when no child before [child] is an old safe point.
 * Returns [container] when the walk passes [SAFE_POINT_WALK_LIMIT] children and finds no old safe point.
 */
private fun safePointAtOrBefore(type: IReparseableChildrenElementType, container: ASTNode, child: ASTNode?): ASTNode? {
  var steps = 0
  var prev = child
  while (prev != null && !isOldSafePoint(type, container, prev)) {
    if (++steps >= SAFE_POINT_WALK_LIMIT) {
      return container
    }
    prev = prev.treePrev
  }
  return prev
}

/**
 * Merges a range reparse of [IReparseableChildrenElementType].
 * [DiffTree] compares the old children of the range with the new children of the range.
 * [ASTChildRangeStructure] shows each parent with the children of its range only.
 * So [ChildRangeChangeBuilder] maps the events of the root to the real parent.
 */
internal fun mergeChildren(
  fileImpl: PsiFileImpl,
  nodes: NodeReparse.RangeReplaced,
  indicator: ProgressIndicator,
  lastCommittedText: CharSequence,
): DiffLog {
  PsiUtilCore.ensureValid(fileImpl)
  val parent = nodes.oldNode
  val first = nodes.firstOldChild
  val last = nodes.lastOldChild
  val customLanguageASTComparators = CustomLanguageASTComparator.getMatchingComparators(fileImpl)
  val comparator = ASTShallowComparator(indicator, customLanguageASTComparators)
  val oldTreeStructure: ASTStructure = object : ASTChildRangeStructure(parent, first, last) {
    override fun getChildren(astNode: ASTNode, into: Ref<Array<ASTNode>>): Int {
      indicator.checkCanceled()
      return super.getChildren(astNode, into)
    }
  }
  val newTreeStructure: ASTStructure = ASTChildRangeStructure(nodes.newNode, nodes.firstNewChild, nodes.lastNewChild)
  val oldStart = oldTreeStructure.getStartOffset(parent)
  val oldEnd = oldTreeStructure.getEndOffset(parent)
  val oldText = BlockSupportImpl.getOldRootText(parent, oldTreeStructure, lastCommittedText, false)

  val diffLog = DiffLog()
  val builder = ChildRangeChangeBuilder(diffLog, parent, first, last, newTreeStructure)
  DiffTree.diff(oldTreeStructure, newTreeStructure, comparator, builder, oldText)
  // Each change is inside the range, so the length of the parent and of each ancestor changes by the length change of the range.
  val lengthShift = newTreeStructure.getTextLength(nodes.newNode) - (oldEnd - oldStart)
  diffLog.keepLengthsAbove(parent as CompositeElement, lengthShift, RangeReparseVerifier.isEnabled())
  return diffLog
}

/**
 * Maps the events of [DiffTree] over [ASTChildRangeStructure] to the real parent.
 * A replace of the root becomes a delete of each old child of the range and an insert of each new child.
 * An insert into the root counts its position from the child before the range.
 * Other events go to the [DiffLog] unchanged.
 */
private class ChildRangeChangeBuilder(
  private val log: DiffLog,
  private val parent: ASTNode,
  private val first: ASTNode,
  private val last: ASTNode,
  private val newStructure: ASTStructure,
) : DiffTreeChangeBuilder<ASTNode, ASTNode> {
  override fun nodeReplaced(oldChild: ASTNode, newChild: ASTNode) {
    if (oldChild !== parent) {
      log.nodeReplaced(oldChild, newChild)
      return
    }
    var child = first
    while (true) {
      log.nodeDeleted(parent, child)
      if (child === last) break
      child = child.treeNext
    }
    val newChildren = Ref<Array<ASTNode>>()
    val count = newStructure.getChildren(newChild, newChildren)
    // The deletes keep the child before the range, so each new child goes after it or after the new child before.
    var anchor: ASTNode? = first.treePrev
    for (i in 0 until count) {
      val newChildAt = newChildren.get()[i]
      log.nodeInsertedAfter(parent, newChildAt, anchor)
      anchor = newChildAt
    }
  }

  override fun nodeDeleted(oldParent: ASTNode, oldNode: ASTNode) {
    log.nodeDeleted(oldParent, oldNode)
  }

  override fun nodeInserted(oldParent: ASTNode, newNode: ASTNode, pos: Int) {
    if (oldParent !== parent) {
      log.nodeInserted(oldParent, newNode, pos)
      return
    }
    // The position counts the children of the range. Nothing in the range changes the child before it, so the insert counts from that child.
    log.nodeInsertedAt(parent, newNode, first.treePrev, pos)
  }
}

/**
 * The stop of a range reparse of [IReparseableChildrenElementType].
 * The parse ends at the first safe point that the parser declares at the start of an old child after the change.
 * [isCut] must accept that child. That child must start after `first`, so the range holds an old child.
 * The builder declares the safe points in increasing order, so the walk over the old children moves forward.
 * A rollback of the parser can move back, and then the walk starts again.
 *
 * @param first        the first old child of the range
 * @param lastChanged  the direct child of [container] that holds the char after the change
 * @param rangeStart   the offset of the range, the same in the old and the new text
 * @param changedEnd   the old offset of the first char after the change
 */
internal class StopAtOldSafePoint(
  private val type: IReparseableChildrenElementType,
  private val container: ASTNode,
  first: ASTNode,
  lastChanged: ASTNode,
  private val rangeStart: Int,
  changedEnd: Int,
  private val lengthShift: Int,
) : ChildrenReparseStop {
  private val minOldOffset = max(changedEnd, first.startOffset + 1)
  /** The first old child that can be the cut. */
  private val firstCandidate: ASTNode?
  private var cursor: ASTNode?
  private var cut: ASTNode? = null

  init {
    var candidate: ASTNode? = lastChanged
    while (candidate != null && candidate.startOffset < minOldOffset) {
      candidate = candidate.treeNext
    }
    firstCandidate = candidate
    cursor = candidate
  }

  /**
   * Returns the old end offset of the text of a parse: the end of the first old child after the change that [isCut] accepts.
   * Returns -1 when no such child is after the change, because then the parse cannot stop.
   * Returns -1 also when no such child is among the first [SAFE_POINT_WALK_LIMIT] children of the walk.
   */
  fun windowEnd(): Int {
    var steps = 0
    var child = firstCandidate
    while (child != null && steps < SAFE_POINT_WALK_LIMIT) {
      if (isCut(type, container, child)) {
        return child.startOffset + child.textLength
      }
      child = child.treeNext
      steps++
    }
    return -1
  }

  override fun isStopAt(offset: Int): Boolean {
    if (cut != null) {
      return false
    }
    val oldOffset = rangeStart + offset - lengthShift
    if (oldOffset < minOldOffset) {
      return false
    }
    val current = cursor
    if (current == null || current.startOffset > oldOffset) {
      cursor = firstCandidate
    }
    var child = cursor
    while (child != null && child.startOffset <= oldOffset) {
      val childOffset = child.startOffset
      if (childOffset < oldOffset) {
        cursor = child.treeNext
        child = child.treeNext
        continue
      }
      if (childOffset == oldOffset && isCut(type, container, child)) {
        cut = child
        return true
      }
      break
    }
    return false
  }

  override fun getCutChild(): ASTNode? = cut
}
