// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ClientProperty
import com.intellij.ui.tree.sections.ClassicTreeViewSettings
import com.intellij.ui.tree.sections.SectionTreePainter
import com.intellij.ui.tree.sections.SectionTreeRowGaps
import com.intellij.ui.tree.sections.addTreeModelListener
import com.intellij.ui.tree.sections.isLocationInTopLevelRowIcon
import com.intellij.ui.tree.sections.topLevelRowHoverChevron
import com.intellij.ui.tree.ui.Control
import com.intellij.ui.tree.ui.DefaultControl
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.launchOnShow
import com.intellij.util.ui.tree.TreeModelAdapter
import com.intellij.util.ui.tree.TreeUtil
import com.intellij.vcs.git.icons.GitIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Graphics
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.tree.TreePath

/**
 * The look of the project rows of the branches tree, see [BranchNodeDescriptor.Project]. A project row looks as the row
 * of a project in the Workspace tree of JetBrains Focus, and the tree takes the geometry of that tree,
 * see [SectionTreePainter]:
 * - A project row has a gap above it, see [SectionTreeRowGaps], and no chevron in the gutter.
 * - A project row shows the closed folder icon, and the open one while it is expanded. While the pointer hovers the row,
 *   it shows the chevron in place of the icon, and a click on the icon toggles the row.
 * - A row below a project row loses one indent level, so its chevron stands below the icon of the project row.
 *
 * The look applies only while the tree shows project rows, see [isOn]. Else the tree keeps its own look. With the option
 * "Classic Tree View" on, see [ClassicTreeViewSettings], the tree keeps its own look too, and a project row shows the
 * folder icon of the platform.
 */
internal class BranchesTreeProjectRows(private val tree: BranchesTreeComponent, parentDisposable: Disposable) {
  private val gaps = SectionTreeRowGaps(tree, ::topInset)
  private val painter = SectionTreePainter(classic = { false }, topLevelChevronOnHover = { true })
  private val chevron = DefaultControl()

  /** Whether the tree has the look of this class now, see [applyLook]. */
  var isOn: Boolean = false
    private set

  init {
    gaps.measureAgainOnTopLevelChange(parentDisposable)
    addTreeModelListener(tree, parentDisposable, TreeModelAdapter.create { _, _ -> applyLook() })
    val iconClickListener = object : MouseAdapter() {
      override fun mouseClicked(e: MouseEvent) = toggleOnIconClick(e)
    }
    tree.addMouseListener(iconClickListener)
    Disposer.register(parentDisposable) { tree.removeMouseListener(iconClickListener) }
    tree.launchOnShow("Git Dashboard Tree Look") {
      withContext(Dispatchers.EDT) {
        ClassicTreeViewSettings.getInstance().classicTreeView.collect { applyLook() }
      }
    }
    applyLook()
  }

  /**
   * Gives the tree the look of project rows while it shows them, and its own look otherwise. The tree then measures its
   * rows again.
   */
  fun applyLook() {
    val on = hasProjectRows(tree) && !ClassicTreeViewSettings.getInstance().classicTreeView.value
    if (on == isOn) return
    isOn = on
    ClientProperty.put(tree, Control.Painter.KEY, if (on) painter else null)
    applyRowHeight()
    TreeUtil.invalidateCacheAndRepaint(tree.ui)
  }

  /**
   * The tree UI takes the height of a row from its renderer only while the tree has no row height. A gap needs it. The
   * tree calls it again after a change of the theme, because a row height that the tree sets itself does not follow the
   * theme.
   */
  fun applyRowHeight() {
    tree.rowHeight = if (isOn) 0 else JBUI.CurrentTheme.Tree.rowHeight()
  }

  /** The gap above the row that [path] leads to. Only a project row after the first one has a gap. */
  fun topInset(path: TreePath): Int = if (isOn) SectionTreeRowGaps.treeTopInset(tree, path) else 0

  /** The tree calls it after it paints its rows. */
  fun paintGaps(g: Graphics) {
    if (isOn) gaps.paint(g)
  }

  /**
   * The icon of the project row [row]: the chevron while the pointer hovers the row, else the folder icon, open while
   * the row is expanded.
   */
  fun projectRowIcon(tree: JTree, row: Int, leaf: Boolean, expanded: Boolean, selected: Boolean): Icon {
    if (!isOn) return AllIcons.Nodes.Folder
    return topLevelRowHoverChevron(tree, chevron, row, leaf, expanded, selected)
           ?: if (expanded && !leaf) GitIcons.ProjectFolderOpened else GitIcons.ProjectFolder
  }

  /** A click on the icon of a project row toggles the row, as a click on the chevron in the gutter does. */
  private fun toggleOnIconClick(e: MouseEvent) {
    if (!isOn || e.isConsumed || !SwingUtilities.isLeftMouseButton(e) || e.clickCount != 1) return
    if (e.isShiftDown || e.isControlDown || e.isMetaDown || e.isAltDown) return
    val path = tree.getPathForLocation(e.x, e.y) ?: return
    if (!isLocationInTopLevelRowIcon(tree, path, e.point, topInset(path))) return
    if (tree.isExpanded(path)) tree.collapsePath(path) else tree.expandPath(path)
    e.consume()
  }

  companion object {
    /** Whether [tree] shows project rows: the top-level rows of a workspace of several projects. */
    private fun hasProjectRows(tree: JTree): Boolean {
      val model = tree.model ?: return false
      val root = model.root ?: return false
      if (model.getChildCount(root) == 0) return false
      return (model.getChild(root, 0) as? BranchTreeNode)?.getNodeDescriptor() is BranchNodeDescriptor.Project
    }
  }
}
