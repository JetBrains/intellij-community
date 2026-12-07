// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.tree

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.LoadingNode
import com.intellij.ui.tree.PlaceholderNode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

@TestApplication
internal class TreeChildrenLoadWatcherTest {
  private val root = DefaultMutableTreeNode("root")
  private val dir = DefaultMutableTreeNode("dir")
  private val sibling = DefaultMutableTreeNode("sibling")
  private val model = DefaultTreeModel(root)
  private val listener = RecordingListener()
  private val watcher = TreeChildrenLoadWatcher(model, TreePath(arrayOf<Any>(root, dir)), listener)

  init {
    root.add(dir)
    root.add(sibling)
  }

  @Test
  fun `real children at the start are reported at once`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      dir.add(DefaultMutableTreeNode("a"))
      dir.add(DefaultMutableTreeNode("b"))
      watcher.start()
    }
    assertThat(listener.results).containsExactly("loaded 2")
  }

  @Test
  fun `real children that replace a loading node are reported`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      dir.add(LoadingNode())
      watcher.start()
      assertThat(listener.results).isEmpty()
      removeFirstChild()
      insertChildren("a", "b")
    }
    assertThat(listener.results).containsExactly("loaded 2")
  }

  @Test
  fun `real children are reported after a start with no children`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      watcher.start()
    }
    withContext(Dispatchers.UI) {
      model.insertNodeInto(LoadingNode(), dir, 0)
      assertThat(listener.results).isEmpty()
    }
    withContext(Dispatchers.UI) {
      removeFirstChild()
      insertChildren("a")
    }
    assertThat(listener.results).containsExactly("loaded 1")
  }

  @Test
  fun `a placeholder user object is not a real child`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      dir.add(DefaultMutableTreeNode(TestPlaceholder))
      watcher.start()
      assertThat(listener.results).isEmpty()
      removeFirstChild()
      insertChildren("a")
    }
    assertThat(listener.results).containsExactly("loaded 1")
  }

  @Test
  fun `an empty node is reported after its loading node goes away`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      dir.add(LoadingNode())
      watcher.start()
      removeFirstChild()
      assertThat(listener.results).isEmpty()
    }
    assertThat(listener.firstResult.await()).isEqualTo("loaded 0")
  }

  @Test
  fun `the removal of the node is reported`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      dir.add(LoadingNode())
      watcher.start()
      model.removeNodeFromParent(sibling)
      assertThat(listener.results).isEmpty()
      model.removeNodeFromParent(dir)
    }
    assertThat(listener.results).containsExactly("removed")
  }

  @Test
  fun `a structure change above the node is reported as a removal`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      dir.add(LoadingNode())
      watcher.start()
      model.nodeStructureChanged(root)
    }
    assertThat(listener.results).containsExactly("removed")
  }

  @Test
  fun `a stopped watcher reports nothing`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      dir.add(LoadingNode())
      watcher.start()
      watcher.stop()
      removeFirstChild()
      insertChildren("a")
    }
    assertThat(listener.results).isEmpty()
  }

  private fun removeFirstChild() {
    model.removeNodeFromParent(dir.firstChild as DefaultMutableTreeNode)
  }

  /**
   * Inserts the children with one event, as a tree model does when it loads the children.
   */
  private fun insertChildren(vararg names: String) {
    val firstIndex = dir.childCount
    for (name in names) {
      dir.add(DefaultMutableTreeNode(name))
    }
    model.nodesWereInserted(dir, IntArray(names.size) { firstIndex + it })
  }

  private class RecordingListener : TreeChildrenLoadWatcher.Listener {
    val results: MutableList<String> = mutableListOf()
    val firstResult: CompletableDeferred<String> = CompletableDeferred()

    override fun childrenLoaded(childCount: Int) {
      record("loaded $childCount")
    }

    override fun nodeRemoved() {
      record("removed")
    }

    private fun record(result: String) {
      results.add(result)
      firstResult.complete(result)
    }
  }

  private object TestPlaceholder : PlaceholderNode
}
