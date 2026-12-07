// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.tree

import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.tree.TreeModelAdapter.EventType
import org.jetbrains.annotations.ApiStatus
import javax.swing.SwingUtilities
import javax.swing.event.TreeModelEvent
import javax.swing.event.TreeModelListener
import javax.swing.tree.TreeModel
import javax.swing.tree.TreePath

/**
 * Watches the children of the node at the [path] in the [model].
 * It tells the [listener] when the real children of the node arrive.
 *
 * A real child is a child that is not a placeholder, see [TreeUtil.isPlaceholderNode].
 * The real children arrive when the node has at least one child and no placeholder child.
 * The watcher reports an empty node only after a change of its children, and only if it has no children at the next EDT event.
 * A model can remove a placeholder before it inserts the real children, so the watcher waits for that event.
 *
 * The watcher does not request the children. The caller expands the node, or makes the model load the children in another way.
 * The watcher never reports an empty node with no change of its children, so the caller needs a timeout.
 *
 * The watcher calls the [listener] at most once, on the EDT, and then it stops.
 */
@ApiStatus.Internal
class TreeChildrenLoadWatcher(
  private val model: TreeModel,
  private val path: TreePath,
  private val listener: Listener,
) {
  /**
   * Gets the result of a [TreeChildrenLoadWatcher].
   */
  interface Listener {
    /**
     * Tells that the real children of the node arrived.
     * The [childCount] is the count of the real children, and it is 0 for an empty node.
     */
    fun childrenLoaded(childCount: Int)

    /**
     * Tells that the node left the model, so its children cannot arrive.
     * The model removed the node or one of its ancestors, or it replaced the structure above the node.
     */
    fun nodeRemoved()
  }

  private var modelListener: TreeModelListener? = null
  private var isStopped = false
  private var isEmptyCheckScheduled = false

  /**
   * Starts to watch the children.
   * If the real children are in the model already, the watcher calls the listener before this method returns.
   *
   * The watcher reads the children through the [model].
   * A lazy model can start to load the children when the watcher reads them.
   */
  @RequiresEdt
  fun start() {
    if (isStopped || modelListener != null) return
    val modelListener = TreeModelAdapter.create { event, type -> processModelEvent(event, type) }
    model.addTreeModelListener(modelListener)
    this.modelListener = modelListener
    checkChildren(isAfterChange = false)
  }

  /**
   * Stops to watch the children. After this call, the listener gets no calls.
   */
  @RequiresEdt
  fun stop() {
    isStopped = true
    val modelListener = modelListener ?: return
    this.modelListener = null
    model.removeTreeModelListener(modelListener)
  }

  private fun processModelEvent(event: TreeModelEvent, type: EventType) {
    if (isStopped) return
    val eventPath = event.treePath
    when {
      eventPath == null -> finishWithRemovedNode()
      eventPath == path -> checkChildren(isAfterChange = true)
      eventPath.isDescendant(path) -> processAncestorEvent(event, eventPath, type)
    }
  }

  private fun processAncestorEvent(event: TreeModelEvent, ancestorPath: TreePath, type: EventType) {
    when (type) {
      EventType.StructureChanged -> finishWithRemovedNode()
      EventType.NodesRemoved -> {
        val childOnPath = path.getPathComponent(ancestorPath.pathCount)
        val removedChildren = event.children
        if (removedChildren == null || removedChildren.any { it == childOnPath }) {
          finishWithRemovedNode()
        }
      }
      EventType.NodesInserted, EventType.NodesChanged -> { }
    }
  }

  private fun checkChildren(isAfterChange: Boolean) {
    val node = path.lastPathComponent
    val childCount = model.getChildCount(node)
    for (i in 0 until childCount) {
      if (TreeUtil.isPlaceholderNode(model.getChild(node, i))) return
    }
    if (childCount > 0) {
      stop()
      listener.childrenLoaded(childCount)
    }
    else if (isAfterChange) {
      scheduleEmptyCheck()
    }
  }

  private fun scheduleEmptyCheck() {
    if (isEmptyCheckScheduled) return
    isEmptyCheckScheduled = true
    SwingUtilities.invokeLater {
      isEmptyCheckScheduled = false
      if (!isStopped && model.getChildCount(path.lastPathComponent) == 0) {
        stop()
        listener.childrenLoaded(0)
      }
    }
  }

  private fun finishWithRemovedNode() {
    stop()
    listener.nodeRemoved()
  }
}
