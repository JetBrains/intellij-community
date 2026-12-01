// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree.ui

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.treeStructure.Tree
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeCellRenderer

private const val ROW_COUNT = 100

@TestApplication
internal class DefaultTreeUIRendererRemovalTest {
  @Test
  fun `rows that share a renderer remove it from the renderer pane once, after the current event`(): Unit = timeoutRunBlocking {
    val renderer = RemovalCountingRenderer()
    val afterEvent = CompletableDeferred<RendererState>()
    val removalsInEvent = withContext(Dispatchers.UI) {
      val tree = createDisplayableTree(renderer)
      for (row in 0 until tree.rowCount) {
        tree.getRowBounds(row)
      }
      // this event comes after the removal that the measurements scheduled
      EventQueue.invokeLater {
        afterEvent.complete(RendererState(renderer.removals, renderer.parent))
        tree.removeNotify()
      }
      renderer.removals
    }
    val state = afterEvent.await()

    assertThat(removalsInEvent).isZero()
    assertThat(state.removals).isEqualTo(1)
    assertThat(state.parent).isNull()
  }

  private fun createDisplayableTree(renderer: TreeCellRenderer): JTree {
    val root = DefaultMutableTreeNode()
    repeat(ROW_COUNT) { root.add(DefaultMutableTreeNode("Node $it")) }
    val tree = Tree(DefaultTreeModel(root))
    tree.setUI(DefaultTreeUI())
    tree.isRootVisible = false
    tree.rowHeight = 0
    tree.cellRenderer = renderer
    tree.addNotify()
    return tree
  }
}

private data class RendererState(val removals: Int, val parent: Container?)

/** One renderer component with one child, which all rows share. */
private class RemovalCountingRenderer : JPanel(BorderLayout()), TreeCellRenderer {
  private val label = JLabel()

  var removals: Int = 0
    private set

  init {
    add(label, BorderLayout.CENTER)
  }

  override fun getTreeCellRendererComponent(
    tree: JTree,
    value: Any?,
    selected: Boolean,
    expanded: Boolean,
    leaf: Boolean,
    row: Int,
    hasFocus: Boolean,
  ): Component {
    label.text = value.toString()
    return this
  }

  override fun removeNotify() {
    removals++
    super.removeNotify()
  }
}
