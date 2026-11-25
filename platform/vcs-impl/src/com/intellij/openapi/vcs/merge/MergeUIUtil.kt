// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.treeStructure.treetable.TreeTable
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JComponent
import javax.swing.JTable
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode

internal object MergeUIUtil {
  fun installPopupAutoCloseOnResize(owner: JComponent): ComponentAdapter? {
    val window = SwingUtilities.getWindowAncestor(owner) ?: return null

    val listener = object : ComponentAdapter() {
      override fun componentMoved(e: ComponentEvent) = cancelChildPopups()
      override fun componentResized(e: ComponentEvent) = cancelChildPopups()
      private fun cancelChildPopups() {
        JBPopupFactory.getInstance().getChildPopups(window).forEach { it.cancel() }
      }
    }
    window.addComponentListener(listener)
    return listener
  }

  fun getFileAtRow(jTable: JTable, row: Int): VirtualFile? {
    val treeTable = jTable as? TreeTable ?: return null
    val path = treeTable.tree.getPathForRow(row) ?: return null
    return extractVirtualFile(path.lastPathComponent)
  }

  private fun extractVirtualFile(node: Any?): VirtualFile? = when (node) {
    is DefaultMutableTreeNode -> extractVirtualFile(node.userObject)
    is VirtualFile -> node
    is FilePath -> node.virtualFile
    else -> null
  }

  /** The file column, then the yours column and the theirs column of the merge session. */
  private const val FILE_YOURS_THEIRS_COLUMN_COUNT = 3

  /**
   * Returns a Pair of columns labels or `Yours` and `Theirs` as a fallback.
   */
  internal fun getYoursAndTheirsLabels(columnNames: List<String>) =
    if (columnNames.size == FILE_YOURS_THEIRS_COLUMN_COUNT) {
      Pair(columnNames[1], columnNames[2])
    }
    else {
      Pair(VcsBundle.message("multiple.file.merge.dialog.branch.name.yours"),
           VcsBundle.message("multiple.file.merge.dialog.branch.name.theirs"))
    }
}
