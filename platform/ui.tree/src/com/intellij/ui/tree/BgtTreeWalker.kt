// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.util.concurrency.Invoker
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import javax.swing.tree.TreePath

internal abstract class BgtTreeWalker<N : Any>(
  private val visitor: TreeVisitor,
  private val background: Invoker,
  private val foreground: Invoker,
  private val convert: (N) -> Any,
) : TreeWalkerBase<N>() {

  val promise: AsyncPromise<TreePath> = AsyncPromise()

  /**
   * The [nodes] of one tree level under [path].
   * The list never changes, so a background task can read it.
   * [next] is the index of the next node to visit. Only the EDT reads and changes it.
   */
  private inner class Level(val path: TreePath?, val nodes: List<N>) {
    var next: Int = 0
  }

  /**
   * The first node in a run of siblings that the visitor does not skip:
   * its [index] on the level, its [path], and the [action] of the visitor.
   */
  private class Visited(val index: Int, val path: TreePath, val action: TreeVisitor.Action)

  private val stack = ArrayDeque<Level>()
  @set:RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private var state: State = InitialState
    set(value) {
      checkValidStateTransition(field, value)
      field = value
    }
  private val lookingForNextNode = LookingForNextNode()
  private val visitingNode = VisitingNode()
  private val requestingChildren = RequestingChildren()
  private val success = Success()
  private val failure = Failure()

  override fun promise(): Promise<TreePath> = promise

  @RequiresEdt
  override fun start(node: N?) {
    if (node != null) {
      stack.addLast(Level(null, listOf(node)))
    }
    lookingForNextNode.enter()
  }

  @RequiresEdt
  override fun setChildren(children: Collection<N>) {
    requestingChildren.setChildren(children)
  }

  @RequiresEdt
  override fun setError(error: Throwable) {
    failure.enter(error)
  }

  private fun checkValidStateTransition(oldState: State, newState: State) {
    val valid = when (newState) {
      InitialState -> false
      lookingForNextNode -> oldState == InitialState || oldState == visitingNode || oldState == requestingChildren
      visitingNode -> oldState == lookingForNextNode
      requestingChildren -> oldState == visitingNode
      success -> oldState == lookingForNextNode || oldState == visitingNode
      failure -> oldState != success
      else -> false
    }
    if (!valid) {
      throw IllegalStateException("Invalid state transition in BgtTreeWalker: $oldState -> $newState")
    }
  }

  private abstract class State

  private object InitialState : State()

  private inner class LookingForNextNode : State() {

    fun enter() {
      state = this
      debug("Looking for next node")
      while (true) {
        val level = stack.lastOrNull()
        if (level == null) {
          debug("No nodes remaining in the tree")
          success.enter(null)
          return
        }
        if (level.next == level.nodes.size) {
          debug("No nodes remaining on the level, going up")
          stack.removeLast()
          continue
        }
        visitingNode.enter(level)
        return
      }
    }

  }

  private inner class VisitingNode : State() {

    fun enter(level: Level) {
      state = this
      val edtBgtVisitor = visitor as? EdtBgtTreeVisitor
      if (edtBgtVisitor != null) {
        visitNode(level, edtBgtVisitor)
      }
      else {
        visitSiblings(level)
      }
    }

    /**
     * Visits only the next node of [level], because [EdtBgtTreeVisitor] runs its hooks on the EDT for each node.
     */
    private fun visitNode(level: Level, edtBgtVisitor: EdtBgtTreeVisitor) {
      val node = level.nodes[level.next++]
      val path = TreePathUtil.createTreePath(level.path, convert(node))
      debug("Visiting node ", node, path)
      val preVisitResult = edtBgtVisitor.preVisitEDT(path)
      if (preVisitResult != null) {
        processVisitResult(preVisitResult, path, node)
        return
      }
      background.computeLater {
        visitor.visit(path)
      }.onSuccess { action ->
        foreground.invokeLater {
          processVisitResult(edtBgtVisitor.postVisitEDT(path, action!!), path, node)
        }
      }.onError { error ->
        foreground.invokeLater {
          failure.enter(error)
        }
      }
    }

    /**
     * Visits the next nodes of [level] in one background task, while the visitor skips their children.
     * The task changes no walker state, so the invoker can restart it after a write action.
     * The task keeps its progress in `next`, so a restarted task does not visit a skipped node again.
     * The cancellation check before each node lets a pending write action stop the task.
     */
    private fun visitSiblings(level: Level) {
      val parentPath = level.path
      val nodes = level.nodes
      var next = level.next
      background.computeLater<Visited?> {
        while (next < nodes.size) {
          ProgressManager.checkCanceled()
          val node = nodes[next]
          val path = TreePathUtil.createTreePath(parentPath, convert(node))
          debug("Visiting node ", node, path)
          val action = visitor.visit(path)
          if (action != TreeVisitor.Action.SKIP_CHILDREN) {
            return@computeLater Visited(next, path, action)
          }
          next++
        }
        null
      }.onSuccess { visited ->
        foreground.invokeLater {
          processSiblingsResult(level, visited)
        }
      }.onError { error ->
        foreground.invokeLater {
          failure.enter(error)
        }
      }
    }

    private fun processSiblingsResult(level: Level, visited: Visited?) {
      if (visited == null) {
        debug("All remaining nodes on the level skip their children")
        level.next = level.nodes.size
        lookingForNextNode.enter()
        return
      }
      level.next = visited.index + 1
      processVisitResult(visited.action, visited.path, level.nodes[visited.index])
    }

    private fun processVisitResult(visitResult: TreeVisitor.Action, path: TreePath, node: N) {
      when (visitResult) {
        TreeVisitor.Action.INTERRUPT -> {
          success.enter(path)
        }
        TreeVisitor.Action.CONTINUE -> {
          requestingChildren.enter(node, path)
        }
        TreeVisitor.Action.SKIP_CHILDREN -> {
          lookingForNextNode.enter()
        }
        TreeVisitor.Action.SKIP_SIBLINGS -> {
          stack.removeLastOrNull()
          lookingForNextNode.enter()
        }
      }
    }

  }

  private inner class RequestingChildren : State() {

    private lateinit var path: TreePath

    fun enter(node: N, path: TreePath) {
      state = this
      debug("Requesting children ", node, path)
      this.path = path
      val children = getChildren(node)
      if (children != null) {
        setChildren(children)
      } // otherwise we expect a setChildren() callback
    }

    fun setChildren(children: Collection<N>) {
      foreground.invokeLater {
        stack.addLast(Level(path, children.toList()))
        lookingForNextNode.enter()
      }
    }

  }

  private inner class Success : State() {

    fun enter(result: TreePath?) {
      if (promise.isDone) {
        warn("Already complete, can't register success $result")
        return
      }
      debug("Entering success state: ", result)
      state = this
      promise.setResult(result)
    }

  }

  private inner class Failure : State() {

    fun enter(error: Throwable) {
      if (promise.isDone) {
        warn("Already complete, can't register failure $error")
        return
      }
      debug("Entering failure state: ", error)
      state = this
      promise.setError(error)
    }

  }

  private fun warn(message: String) {
    LOG.warn("$this(${Thread.currentThread()}): $message")
  }

  // overloads to avoid unnecessary vararg array creation when debugging is off

  private fun debug(message: String) {
    if (LOG.isDebugEnabled) {
      LOG.debug("$this(${Thread.currentThread()}): $message")
    }
  }

  private fun debug(message: String, details: Any?) {
    if (LOG.isDebugEnabled) {
      LOG.debug("$this(${Thread.currentThread()}): $message", details)
    }
  }

  private fun debug(message: String, details1: Any?, details2: Any?) {
    if (LOG.isDebugEnabled) {
      LOG.debug("$this(${Thread.currentThread()}): $message", details1, details2)
    }
  }

}

private val LOG = logger<BgtTreeWalker<*>>()
