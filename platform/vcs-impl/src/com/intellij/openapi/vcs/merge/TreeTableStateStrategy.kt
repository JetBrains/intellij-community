// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.ide.util.treeView.TreeState
import com.intellij.openapi.vcs.changes.ui.ChangesTree
import com.intellij.openapi.vcs.changes.ui.VcsTreeModelData
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.treeStructure.treetable.TreeTable
import com.intellij.util.ui.tree.TreeUtil
import javax.swing.tree.DefaultMutableTreeNode

internal val TreeTable.selectedFiles: List<VirtualFile>
  get() = VcsTreeModelData.selected(tree).userObjects(VirtualFile::class.java)

/**
 * See [ChangesTree.TreeStateStrategy] that cannot be applied to [TreeTable]
 */
internal interface TreeTableStateStrategy<T> {
  fun saveState(table: TreeTable): T

  fun restoreState(table: TreeTable, state: T)
}

internal class SetDefaultTreeStateStrategy : TreeTableStateStrategy<Any?> {
  override fun saveState(table: TreeTable): Any? = null

  override fun restoreState(table: TreeTable, state: Any?) {
    TreeUtil.expandAll(table.tree)
    TreeUtil.promiseSelectFirst(table.tree)
  }
}

internal class OnGroupingChangeTreeStateStrategy : TreeTableStateStrategy<OnGroupingChangeTreeStateStrategy.SelectionState> {
  override fun saveState(table: TreeTable): SelectionState {
    val selectedFiles = table.selectedFiles
    return SelectionState(selectedFiles)
  }

  override fun restoreState(table: TreeTable, state: SelectionState) {
    TreeUtil.expandAll(table.tree)

    val newRoot = table.tree.model.root as DefaultMutableTreeNode
    // One walk finds the nodes of all the selected files. A selected group node selects each of its files.
    val nodesByUserObject = HashMap<Any?, DefaultMutableTreeNode>()
    TreeUtil.treeNodeTraverser(newRoot).filter(DefaultMutableTreeNode::class.java).forEach { node ->
      nodesByUserObject.putIfAbsent(node.userObject, node)
    }
    val treePaths = state.selectedFiles
      .mapNotNull { file -> nodesByUserObject[file] }
      .map { node -> TreeUtil.getPath(newRoot, node) }
    TreeUtil.selectPaths(table.tree, treePaths)

    if (table.tree.selectionCount == 0) {
      TreeUtil.promiseSelectFirstLeaf(table.tree)
    }
  }

  class SelectionState(val selectedFiles: List<VirtualFile>)
}

internal class OnModelChangeTreeStateStrategy : TreeTableStateStrategy<OnModelChangeTreeStateStrategy.SelectionState> {
  override fun saveState(table: TreeTable): SelectionState {
    val treeState = TreeState.createOn(table.tree, false, true)
    val firstSelectedIndex = table.selectionModel.minSelectionIndex
    return SelectionState(treeState, firstSelectedIndex)
  }

  override fun restoreState(table: TreeTable, state: SelectionState) {
    state.treeState.applyTo(table.tree)
    TreeUtil.expandAll(table.tree)
    if (table.tree.selectionCount == 0) {
      val toSelect = state.firstSelectedIndex.coerceAtMost(table.rowCount - 1)
      table.selectionModel.setSelectionInterval(toSelect, toSelect)
    }
  }

  class SelectionState(val treeState: TreeState, val firstSelectedIndex: Int)
}
