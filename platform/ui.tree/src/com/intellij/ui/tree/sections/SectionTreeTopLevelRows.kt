// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.ui.tree.sections

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.hover.TreeHoverListener
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.tree.ui.Control
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import java.awt.Point
import java.beans.PropertyChangeListener
import javax.swing.Icon
import javax.swing.JTree
import javax.swing.event.TreeModelEvent
import javax.swing.event.TreeModelListener
import javax.swing.tree.TreeModel
import javax.swing.tree.TreePath

/** The depth that the tree UI gives a child of the hidden root, see [TreeUtil.getNodeDepth]. */
const val TOP_LEVEL_ROW_DEPTH: Int = 1

/** Whether [path] leads to a top-level row: a child of the hidden root of [tree]. */
fun isTopLevelRow(tree: JTree, path: TreePath): Boolean = TreeUtil.getNodeDepth(tree, path) == TOP_LEVEL_ROW_DEPTH

/**
 * Whether [point] hits the leading icon of the top-level row that [path] leads to, and the row can expand.
 *
 * A tree that shows the chevron of a top-level row in place of its icon toggles the row on a click there, as a click on
 * the chevron in the gutter does. See [topLevelRowHoverChevron].
 *
 * [topInset] is the gap above the row. The bounds of the row include the gap, so a point in the gap does not hit the icon.
 */
fun isLocationInTopLevelRowIcon(tree: JTree, path: TreePath, point: Point, topInset: Int): Boolean {
  if (!isTopLevelRow(tree, path) || tree.model.isLeaf(path.lastPathComponent)) return false
  val bounds = tree.getPathBounds(path) ?: return false
  if (point.y < bounds.y + topInset) return false
  return point.x >= bounds.x && point.x < bounds.x + JBUI.scale(SECTION_TREE_ROW_ICON_SIZE)
}

/**
 * The chevron that the top-level row [row] shows in place of its leading icon, or `null` when the row keeps its icon.
 * Only a row that can expand shows it, and only while the pointer hovers the row, see [installSectionTreeRowHover].
 *
 * It picks the selected chevron as the tree UI does for the chevron in the gutter: on a focused selection with a dark
 * background.
 */
fun topLevelRowHoverChevron(tree: JTree, chevron: Control, row: Int, leaf: Boolean, expanded: Boolean, selected: Boolean): Icon? {
  if (leaf || TreeHoverListener.getHoveredRow(tree) != row) return null
  val path = tree.getPathForRow(row) ?: return null
  if (!isTopLevelRow(tree, path)) return null
  val selectedChevron = selected && RenderingUtil.isFocused(tree) && ColorUtil.isDark(RenderingUtil.getBackground(tree, true))
  return chevron.getIcon(expanded, selectedChevron)
}

/**
 * Makes [tree] know its hovered row, see [TreeHoverListener.getHoveredRow], and paint the hover of that row. Only a
 * row that [isRowHoverable] accepts becomes the hovered row.
 *
 * A tree that paints the hover itself has the hover painting of the platform off, see
 * [RenderingUtil.setHoverPaintingDisabled]. The platform then requests no repaint for a new hovered row, so this
 * function repaints the old row and the new row.
 *
 * @return the listener, so a test can drive it
 */
fun installSectionTreeRowHover(tree: JTree, parentDisposable: Disposable, isRowHoverable: (Int) -> Boolean): TreeHoverListener {
  val delegate = TreeHoverListener.DEFAULT as TreeHoverListener
  val listener = object : TreeHoverListener() {
    override fun onHover(tree: JTree, row: Int) {
      val previousRow = getHoveredRow(tree)
      val hoveredRow = if (row >= 0 && !isRowHoverable(row)) -1 else row
      delegate.onHover(tree, hoveredRow)
      if (previousRow != hoveredRow && RenderingUtil.isHoverPaintingDisabled(tree)) {
        TreeUtil.repaintRow(tree, previousRow)
        TreeUtil.repaintRow(tree, hoveredRow)
      }
    }
  }
  listener.addTo(tree, parentDisposable)
  return listener
}

/**
 * The background of the hovered row of a section tree: the hover background of a focused list, and in a bright theme the
 * selection background of a list without the focus.
 */
fun sectionTreeHoverBackground(): Color {
  if (!JBColor.isBright()) return JBUI.CurrentTheme.List.Hover.background(true)
  return JBUI.CurrentTheme.List.Selection.background(false)
}

/**
 * Adds [listener] to the model of [tree], and to each model that the tree gets later. The listener hears a swap of the
 * model as a change of the whole tree: a `treeStructureChanged` event with no path.
 */
fun addTreeModelListener(tree: JTree, parentDisposable: Disposable, listener: TreeModelListener) {
  var model: TreeModel? = tree.model
  val modelSwapListener = PropertyChangeListener {
    model?.removeTreeModelListener(listener)
    model = tree.model
    model?.addTreeModelListener(listener)
    listener.treeStructureChanged(TreeModelEvent(tree, null as TreePath?))
  }
  tree.addPropertyChangeListener(JTree.TREE_MODEL_PROPERTY, modelSwapListener)
  model?.addTreeModelListener(listener)
  Disposer.register(parentDisposable) {
    tree.removePropertyChangeListener(JTree.TREE_MODEL_PROPERTY, modelSwapListener)
    model?.removeTreeModelListener(listener)
  }
}
