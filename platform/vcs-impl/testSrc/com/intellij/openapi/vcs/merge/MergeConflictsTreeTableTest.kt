// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.treeStructure.treetable.ListTreeTableModelOnColumns
import com.intellij.ui.treeStructure.treetable.TreeColumnInfo
import com.intellij.ui.treeStructure.treetable.TreeTable
import com.intellij.util.ui.ColumnInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.table.AbstractTableModel
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

@TestApplication
@RunInEdt(allMethods = true)
internal class MergeConflictsTreeTableTest {
  @Test
  fun dataChangeRestoresManySelectedRowsWithFewSelectionEvents() {
    val table = MergeConflictsTreeTable(createModel())
    table.tree.expandPath(TreePath(table.tree.model.root))
    table.selectionModel.setSelectionInterval(0, ROW_COUNT - 1)
    var selectionEvents = 0
    table.tree.addTreeSelectionListener { selectionEvents++ }

    (table.model as AbstractTableModel).fireTableDataChanged()

    assertEquals((0 until ROW_COUNT).toList(), table.selectedRows.toList())
    assertTrue(selectionEvents <= 4, "A data change fired $selectionEvents tree selection events for $ROW_COUNT selected rows")
  }

  @Test
  fun dataChangeRestoresTheSelectionAsTheTreeTableDoes() {
    val conflictsTable = MergeConflictsTreeTable(createModel())
    val treeTable = TreeTable(createModel()).apply { tree.isRootVisible = false }
    val selections = listOf(listOf(7, 2), listOf(2, 3, 4, 9, 8), listOf(5))

    selections.forEach { rows ->
      val expected = selectAndChangeData(treeTable, rows)
      val actual = selectAndChangeData(conflictsTable, rows)
      assertEquals(expected, actual, "The selection of the rows $rows")
    }
  }
}

private const val ROW_COUNT = 1000

private fun createModel(): ListTreeTableModelOnColumns {
  val root = DefaultMutableTreeNode()
  (0 until ROW_COUNT).forEach { root.add(DefaultMutableTreeNode("row $it")) }
  return ListTreeTableModelOnColumns(root, arrayOf<ColumnInfo<*, *>>(TreeColumnInfo("Name")))
}

/**
 * Selects the paths of the [rows] in the tree in their order, fires a data change, and returns the selected rows, the anchor and the lead.
 */
private fun selectAndChangeData(table: TreeTable, rows: List<Int>): Triple<List<Int>, Int, Int> {
  val tree = table.tree
  tree.expandPath(TreePath(tree.model.root))
  tree.selectionPaths = rows.map { tree.getPathForRow(it) }.toTypedArray()
  (table.model as AbstractTableModel).fireTableDataChanged()
  val selectionModel = table.selectionModel
  return Triple(table.selectedRows.toList(), selectionModel.anchorSelectionIndex, selectionModel.leadSelectionIndex)
}
