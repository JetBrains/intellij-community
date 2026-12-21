// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree

import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.tree.TreeVisitor.Action
import com.intellij.util.concurrency.Invoker
import com.intellij.util.concurrency.InvokerSupplier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeNode
import javax.swing.tree.TreePath

@TestApplication
class BgtTreeWalkerTest {
  /**
   * The background invoker runs one task at a time, in order.
   * Each visit posts a marker task, and the marker runs after the current task ends.
   * So all visits in one task see the same marker count, and each next task sees a new count.
   */
  @Test
  fun `one background task visits a run of skipped siblings`() {
    val root = node("root", *Array(SIBLINGS) { node("s$it") })
    val target = "s${SIBLINGS - 1}"
    val markersDone = AtomicInteger()
    val markerCounts = ConcurrentHashMap.newKeySet<Int>()
    val found = walk(root) { path, background ->
      if (path.pathCount == 1) return@walk Action.CONTINUE
      markerCounts.add(markersDone.get())
      background.invokeLater { markersDone.incrementAndGet() }
      if (name(path) == target) Action.INTERRUPT else Action.SKIP_CHILDREN
    }
    assertEquals("root/$target", text(found))
    assertEquals(1, markerCounts.size, "background tasks that visit the siblings")
  }

  @Test
  fun `walker visits each node once in tree order`() {
    val root = node("root", node("a"), node("b", node("b1"), node("b2"), node("b3")), node("c"), node("d"))
    val visited = ConcurrentLinkedQueue<String>()
    val found = walk(root) { path, _ ->
      visited.add(text(path))
      when (name(path)) {
        "root", "b" -> Action.CONTINUE
        "b2" -> Action.SKIP_SIBLINGS
        else -> Action.SKIP_CHILDREN
      }
    }
    assertNull(found)
    assertEquals(listOf("root", "root/a", "root/b", "root/b/b1", "root/b/b2", "root/c", "root/d"), visited.toList())
  }

  @Test
  fun `restarted task resumes at the node that it did not finish`() {
    val root = node("root", *Array(10) { node("s$it") })
    val visited = ConcurrentLinkedQueue<String>()
    val cancelled = AtomicBoolean()
    val found = walk(root) { path, _ ->
      val name = name(path)
      visited.add(name)
      if (name == "s5" && cancelled.compareAndSet(false, true)) {
        throw ProcessCanceledException()
      }
      when (name) {
        "root" -> Action.CONTINUE
        "s9" -> Action.INTERRUPT
        else -> Action.SKIP_CHILDREN
      }
    }
    assertEquals("root/s9", text(found))
    assertEquals(listOf("root", "s0", "s1", "s2", "s3", "s4", "s5", "s5", "s6", "s7", "s8", "s9"), visited.toList())
  }
}

private const val SIBLINGS = 50

/**
 * Walks the tree of [root] with a background visitor, which returns the [action] for each path.
 * The second argument of [action] is the background invoker of the model.
 */
private fun walk(root: TreeNode, action: (TreePath, Invoker) -> Action): TreePath? {
  val disposable = Disposer.newDisposable("BgtTreeWalkerTest")
  try {
    val model = BackgroundTreeModel(root, disposable)
    val asyncModel = runInEdtAndGet { AsyncTreeModel(model, false, disposable) }
    val visitor = object : TreeVisitor {
      override fun visitThread(): TreeVisitor.VisitThread = TreeVisitor.VisitThread.BGT

      override fun visit(path: TreePath): Action = action(path, model.invoker)
    }
    return runInEdtAndGet { asyncModel.accept(visitor) }.blockingGet(30, TimeUnit.SECONDS)
  }
  finally {
    runInEdtAndWait { Disposer.dispose(disposable) }
  }
}

/**
 * The invoker uses no read action, so no write action of another test can restart a task.
 */
private class BackgroundTreeModel(root: TreeNode, parent: Disposable) : DefaultTreeModel(root), InvokerSupplier {
  private val background = Invoker.forBackgroundThreadWithoutReadAction(parent)

  override fun getInvoker(): Invoker = background
}

private fun node(name: String, vararg children: DefaultMutableTreeNode): DefaultMutableTreeNode {
  return DefaultMutableTreeNode(name).apply { children.forEach(::add) }
}

private fun name(path: TreePath): String = path.lastPathComponent.toString()

private fun text(path: TreePath?): String? = path?.path?.joinToString("/")
