// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree.ui

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import com.intellij.util.ui.tree.WideSelectionTreeUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.JTree
import javax.swing.plaf.TreeUI
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

/** A tree with a subclass of [DefaultTreeUI] gets the platform behavior of a tree with [DefaultTreeUI] itself. */
@TestApplication
internal class DefaultTreeUISubclassTest {
  @Test
  fun `a tree with a subclass of the tree UI is a wide selection tree`(): Unit = timeoutRunBlocking {
    val (plain, subclass) = withContext(Dispatchers.UI) {
      @Suppress("DEPRECATION")
      WideSelectionTreeUI.isWideSelection(treeWith(DefaultTreeUI())) to WideSelectionTreeUI.isWideSelection(treeWith(SubclassTreeUI()))
    }

    assertThat(plain).isTrue()
    assertThat(subclass).isTrue()
  }

  @Test
  fun `a tree with a subclass of the tree UI keeps the selection actions of the tree UI`(): Unit = timeoutRunBlocking {
    val (before, after) = withContext(Dispatchers.UI) {
      val tree = treeWith(SubclassTreeUI())
      val before = SELECTION_ACTIONS.map { tree.actionMap.get(it) }
      TreeUtil.installActions(tree)
      before to SELECTION_ACTIONS.map { tree.actionMap.get(it) }
    }

    assertThat(before).doesNotContainNull()
    assertThat(after).containsExactlyElementsOf(before)
  }

  private fun treeWith(ui: TreeUI): JTree {
    val root = DefaultMutableTreeNode()
    root.add(DefaultMutableTreeNode("Node"))
    val tree = Tree(DefaultTreeModel(root))
    tree.setUI(ui)
    return tree
  }
}

private val SELECTION_ACTIONS = listOf("scrollUpChangeSelection", "scrollDownChangeSelection", "selectPrevious", "selectNext")

private class SubclassTreeUI : DefaultTreeUI()
