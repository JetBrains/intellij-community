// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.lang.ASTNode
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.TextRange
import com.intellij.pom.PomManager
import com.intellij.pom.PomModelAspect
import com.intellij.pom.event.PomModelEvent
import com.intellij.pom.event.PomModelListener
import com.intellij.pom.tree.TreeAspect
import com.intellij.pom.tree.events.impl.TreeChangeEventImpl
import com.intellij.pom.tree.events.impl.TreeChangeImpl
import com.intellij.psi.PsiFile
import org.jetbrains.annotations.TestOnly
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Checks the [TreeChangeEventImpl] of one commit of [file] against the tree before the commit.
 *
 * Create the checker before the commit, in a read action. It records the text of the file and the range of each node of the old tree.
 * Call [listen] before the commit, and [check] after the commit, in a read action.
 * [check] rebuilds the old text of the file from the event and the new tree, and compares it with the recorded text.
 * It also compares the children of each node of the old tree with its old children, by identity.
 * Thus it finds a dropped change that keeps the text, such as a zero-length child or a replacement with a node of the same text.
 * It also compares the text length of each composite node with the sum of the lengths of its children.
 *
 * The event folds a change inside a child into the change of its parent, so for such a child the check compares only the old length.
 */
@TestOnly
internal class TreeChangeEventChecker(private val file: PsiFile) {
  private val root: ASTNode = file.node
  private val oldText: String = root.text
  private val oldRanges = IdentityHashMap<ASTNode, TextRange>()
  private val oldChildren = IdentityHashMap<ASTNode, List<ASTNode>>()
  private val events = ArrayList<TreeChangeEventImpl>()

  init {
    val nodes = ArrayDeque<Pair<ASTNode, Int>>()
    nodes.addLast(root to 0)
    while (nodes.isNotEmpty()) {
      val (node, start) = nodes.removeLast()
      oldRanges[node] = TextRange(start, start + node.textLength)
      var offset = start
      var child = node.firstChildNode
      val children = ArrayList<ASTNode>()
      while (child != null) {
        nodes.addLast(child to offset)
        children.add(child)
        offset += child.textLength
        child = child.treeNext
      }
      oldChildren[node] = children
    }
  }

  /** Collects the tree change events of [file] until [parentDisposable] is disposed. */
  fun listen(parentDisposable: Disposable) {
    val model = PomManager.getModel(file.project)
    val treeAspect = model.getModelAspect(TreeAspect::class.java)
    model.addModelListener(object : PomModelListener {
      override fun modelChanged(event: PomModelEvent) {
        val changeSet = event.getChangeSet(treeAspect) as? TreeChangeEventImpl ?: return
        if (changeSet.rootElement === root) {
          events.add(changeSet)
        }
      }

      override fun isAspectChangeInteresting(aspect: PomModelAspect): Boolean = aspect === treeAspect
    }, parentDisposable)
  }

  /** Returns the problems of the event of the commit, or null when the event gives the old tree. */
  fun check(): String? {
    val problems = ArrayList<String>()
    if (events.size != 1) {
      if (events.isEmpty() && root.text == oldText) return null
      return "the commit sent ${events.size} tree change events, expected 1"
    }
    val event = events.single()
    val changes = event.changedElements.associateWith { event.getChangesByElement(it) as TreeChangeImpl }
    val changedSubtrees = Collections.newSetFromMap(IdentityHashMap<ASTNode, Boolean>())
    for (parent in changes.keys) {
      generateSequence(parent) { it.treeParent }.forEach { changedSubtrees.add(it) }
    }
    val rebuilt = oldTextOf(root, changes, changedSubtrees, problems)
    if (rebuilt != oldText) {
      problems.add("the event does not give the old text\n--- the old text\n$oldText\n--- the old text by the event\n$rebuilt\n--- the event\n$event")
    }
    checkChildren(changes, problems)
    checkLengths(problems)
    return if (problems.isEmpty()) null else problems.joinToString("\n")
  }

  private fun oldTextOf(node: ASTNode, changes: Map<ASTNode, TreeChangeImpl>, changedSubtrees: Set<ASTNode>, problems: MutableList<String>): String {
    if (node !in oldRanges) {
      problems.add("the node $node is not in the old tree and not in the event")
      return node.text
    }
    val change = changes[node]
    if (change != null) return oldTextByChange(node, change, problems)
    if (node !in changedSubtrees) return node.text
    val result = StringBuilder()
    var child = node.firstChildNode
    while (child != null) {
      result.append(oldTextOf(child, changes, changedSubtrees, problems))
      child = child.treeNext
    }
    return result.toString()
  }

  /**
   * Rebuilds the old text of [parent] from its new text and the changes of its children.
   * The offset of a change counts the earlier changes as applied, as for the events that one sends after the other.
   */
  private fun oldTextByChange(parent: ASTNode, change: TreeChangeImpl, problems: MutableList<String>): String {
    val newText = parent.text
    val result = StringBuilder()
    var newPosition = 0
    for (child in change.affectedChildren) {
      val info = change.getChangeByChild(child)
      val newStart = info.offsetInParent
      if (newStart < newPosition || newStart > newText.length) {
        problems.add("the change $info of $parent is not after the previous change")
        return newText
      }
      result.append(newText, newPosition, newStart)
      val oldChild = info.oldChildNode
      val oldRange = oldChild?.let { oldRanges[it] }
      if (oldChild != null && oldRange == null) {
        problems.add("the old child of the change $info of $parent is not in the old tree")
      }
      val oldPiece = oldRange?.substring(oldText) ?: ""
      if (oldPiece.length != info.oldLength) {
        problems.add("the change $info of $parent has the old length ${info.oldLength}, the old tree gives ${oldPiece.length}")
      }
      val newPiece = info.newChild?.text ?: ""
      if (!newText.regionMatches(newStart, newPiece, 0, newPiece.length)) {
        problems.add("the new child of the change $info of $parent is not at its offset")
      }
      if (info.newLength != newPiece.length) {
        problems.add("the change $info of $parent has the new length ${info.newLength}, the new child has ${newPiece.length}")
      }
      result.append(oldPiece)
      newPosition = newStart + newPiece.length
    }
    result.append(newText, newPosition.coerceAtMost(newText.length), newText.length)
    return result.toString()
  }

  /**
   * Compares the children of each node of the old tree with its old children.
   * A node with no change must keep its old children.
   * A changed parent must keep its old children in the same order, when its removed children are left out of the old children, and its inserted children are left out of the new children.
   * The check does not go into an inserted child, nor into a child with a change inside it, because the event folds that change into the change of the parent.
   */
  private fun checkChildren(changes: Map<ASTNode, TreeChangeImpl>, problems: MutableList<String>) {
    val nodes = ArrayDeque<ASTNode>()
    nodes.addLast(root)
    while (nodes.isNotEmpty()) {
      val node = nodes.removeLast()
      val old = oldChildren[node] ?: continue
      val children = node.getChildren(null).asList()
      val change = changes[node]
      if (change == null) {
        if (!sameNodes(children, old)) {
          problems.add("the node $node has other children than in the old tree, and the event has no change of it\n--- the old children\n$old\n--- the new children\n$children")
        }
        nodes.addAll(children)
        continue
      }
      val infos = change.affectedChildren.map { change.getChangeByChild(it) }
      val removed = Collections.newSetFromMap(IdentityHashMap<ASTNode, Boolean>())
      val inserted = Collections.newSetFromMap(IdentityHashMap<ASTNode, Boolean>())
      val affected = Collections.newSetFromMap(IdentityHashMap<ASTNode, Boolean>())
      for (info in infos) {
        val oldChild = info.oldChildNode
        val newChild = info.newChild
        if (oldChild != null && oldChild !== newChild) removed.add(oldChild)
        if (newChild != null && newChild !== oldChild) inserted.add(newChild)
        oldChild?.let { affected.add(it) }
        newChild?.let { affected.add(it) }
      }
      val kept = old.filter { it !in removed }
      val keptByEvent = children.filter { it !in inserted }
      if (!sameNodes(keptByEvent, kept)) {
        problems.add("the event does not give the children of $node\n--- the old children\n$old\n--- the new children\n$children\n--- the change\n$change")
      }
      children.filterTo(nodes) { it !in affected }
    }
  }

  private fun sameNodes(nodes: List<ASTNode>, others: List<ASTNode>): Boolean =
    nodes.size == others.size && nodes.indices.all { nodes[it] === others[it] }

  /** Compares the text length of each composite node with the sum of the lengths of its children. */
  private fun checkLengths(problems: MutableList<String>) {
    val nodes = ArrayDeque<ASTNode>()
    nodes.addLast(root)
    while (nodes.isNotEmpty()) {
      val node = nodes.removeLast()
      var child = node.firstChildNode ?: continue
      var sum = 0
      while (true) {
        sum += child.textLength
        nodes.addLast(child)
        child = child.treeNext ?: break
      }
      if (sum != node.textLength) {
        problems.add("the node $node has the text length ${node.textLength}, its children give $sum")
      }
    }
  }
}
