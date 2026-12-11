// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree.sections

import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.GraphicsConfig
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.ui.ClientProperty
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.hover.TreeHoverListener
import com.intellij.ui.render.RenderingHelper
import com.intellij.ui.tree.ui.Control
import com.intellij.ui.tree.ui.DefaultControl
import com.intellij.ui.tree.ui.DefaultTreeUI
import com.intellij.ui.tree.ui.PlainSelectionTree
import com.intellij.ui.tree.ui.TreeRowHeightEstimateProvider
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.geom.Area
import java.awt.geom.RoundRectangle2D
import javax.swing.JTree
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeExpansionListener
import javax.swing.event.TreeModelEvent
import javax.swing.event.TreeModelListener
import javax.swing.tree.TreePath

/** The gap above a top-level row below a collapsed top-level row, not scaled. */
private const val COLLAPSED_TOP_LEVEL_GAP = 4

/** The gap above a top-level row below an expanded top-level row, not scaled. */
private const val EXPANDED_TOP_LEVEL_GAP = 8

/**
 * The gaps between the top-level rows of a section tree. A top-level row is a child of the hidden root.
 *
 * A gap is the top part of the row below it. The renderer of the tree adds [topInset] above the content of the row, and
 * [paint] fills that part with the background of the tree. So the selection and the hover of a row do not cover its gap.
 * The tree calls [paint] after it paints its rows.
 *
 * [rowBackground] gives the background of a row below its selection and its hover, or `null` for the background of the
 * tree.
 *
 * A row with a gap is higher than the row of the theme. The tree drops the measured height of a row on each change of
 * the row and of its child rows, and it can do so with no repaint. So the value of such a row must give its height
 * through [TreeRowHeightEstimateProvider]: the row height of the theme and [topInset]. Else the rows below it move by
 * the gap, and the next partial repaint paints them over other rows.
 */
@ApiStatus.Internal
class SectionTreeRowGaps(
  private val tree: JTree,
  private val topInset: (TreePath) -> Int,
  private val rowBackground: (TreePath, Int) -> Color? = { _, _ -> null },
) {
  private val defaultControl = DefaultControl()

  fun paint(g: Graphics) {
    if (tree.isRootVisible) return
    val model = tree.model ?: return
    val root = model.root ?: return
    val rootPath = TreePath(root)
    val clip = g.clipBounds
    val previousColor = g.color
    try {
      for (index in 0 until model.getChildCount(root)) {
        val path = rootPath.pathByAddingChild(model.getChild(root, index))
        val inset = topInset(path)
        if (inset <= 0) continue
        val bounds = tree.getPathBounds(path) ?: continue
        if (clip != null && (bounds.y + bounds.height <= clip.y || bounds.y >= clip.y + clip.height)) continue
        g.color = tree.background
        g.fillRect(0, bounds.y, tree.width, inset)
        paintHighlightTopCorners(g, path, bounds, inset)
      }
    }
    finally {
      g.color = previousColor
    }
  }

  /**
   * Gives back the rounded top corners to the highlight of the row below its gap. [DefaultTreeUI] rounds the selection
   * and the hover highlight over the full row, so the gap fill cuts their top corners. This function paints the color
   * below the highlight outside the rounded shape.
   */
  private fun paintHighlightTopCorners(g: Graphics, path: TreePath, rowBounds: Rectangle, inset: Int) {
    if (tree.ui !is DefaultTreeUI || g !is Graphics2D || !paintsRoundedHighlight(tree)) return
    val row = tree.getRowForPath(path)
    val selected = tree.isRowSelected(row)
    if (!selected && row != TreeHoverListener.getHoveredRow(tree)) return
    if (DefaultTreeUI.getBackground(tree, path, row, selected) == null) return

    val painter = ClientProperty.get(tree, Control.Painter.KEY) ?: return
    val control = ClientProperty.get(tree, Control.CUSTOM_CONTROL)?.apply(path) ?: defaultControl
    val depth = TreeUtil.getNodeDepth(tree, path)
    val leaf = tree.model.isLeaf(path.lastPathComponent)
    val helper = RenderingHelper(tree)
    val left = highlightLeft(helper, painter, control, depth, leaf)
    val right = highlightRight(helper, painter, control, depth, leaf, row, rowBounds.width)

    val arc = JBUI.CurrentTheme.Tree.ARC.get()
    val radius = (arc + 1) / 2
    val top = rowBounds.y + inset
    val corners = Area(Rectangle(left, top, radius, radius))
    corners.add(Area(Rectangle(right - radius, top, radius, radius)))
    corners.subtract(Area(RoundRectangle2D.Double(
      left.toDouble(), top.toDouble(), (right - left).toDouble(), (rowBounds.height - inset).toDouble(), arc.toDouble(), arc.toDouble(),
    )))
    val config = GraphicsConfig(g)
    try {
      config.setupAAPainting()
      g.color = rowBackground(path, row) ?: tree.background
      g.fill(corners)
    }
    finally {
      config.restore()
    }
  }

  /** The left edge of the rounded highlight of a row, as `DefaultTreeUI.paint` computes it. */
  private fun highlightLeft(helper: RenderingHelper, painter: Control.Painter, control: Control, depth: Int, leaf: Boolean): Int {
    val rendererOffset = painter.getRendererOffset(control, depth, leaf)
    val controlOffset = painter.getControlOffset(control, depth, leaf)
    val offset = if (controlOffset < 0) rendererOffset else controlOffset
    return minOf(helper.x + JBUI.scale(DefaultTreeUI.HORIZONTAL_SELECTION_OFFSET), tree.insets.left + offset)
  }

  /** The right edge of the rounded highlight of a row, as `DefaultTreeUI.paint` computes it. */
  private fun highlightRight(
    helper: RenderingHelper, painter: Control.Painter, control: Control, depth: Int, leaf: Boolean, row: Int, rendererWidth: Int,
  ): Int {
    val treeRight = helper.x + helper.width - JBUI.scale(DefaultTreeUI.HORIZONTAL_SELECTION_OFFSET)
    if (!helper.isShrinkingSelectionDisabled(row)) return treeRight
    val rendererRight = tree.insets.left + painter.getRendererOffset(control, depth, leaf) + rendererWidth + JBUI.scale(4)
    return maxOf(treeRight, rendererRight)
  }

  /**
   * Makes the tree measure its rows again when a top-level row expands or collapses, and when the set of the top-level
   * rows changes. A tree whose [topInset] is [treeTopInset] needs it, because the tree UI keeps the height of a row.
   */
  fun measureAgainOnTopLevelChange(parentDisposable: Disposable) {
    val expansionListener = object : TreeExpansionListener {
      override fun treeExpanded(event: TreeExpansionEvent) = topLevelRowToggled(event.path)

      override fun treeCollapsed(event: TreeExpansionEvent) = topLevelRowToggled(event.path)
    }
    val modelListener = object : TreeModelListener {
      override fun treeNodesChanged(event: TreeModelEvent) = Unit

      override fun treeNodesInserted(event: TreeModelEvent) = topLevelRowsChanged(event)

      override fun treeNodesRemoved(event: TreeModelEvent) = topLevelRowsChanged(event)

      override fun treeStructureChanged(event: TreeModelEvent) = topLevelRowsChanged(event)
    }
    tree.addTreeExpansionListener(expansionListener)
    addTreeModelListener(tree, parentDisposable, modelListener)
    Disposer.register(parentDisposable) { tree.removeTreeExpansionListener(expansionListener) }
  }

  private fun topLevelRowToggled(path: TreePath) {
    if (isTopLevelRow(tree, path)) measureAgain()
  }

  private fun topLevelRowsChanged(event: TreeModelEvent) {
    // The path of the event leads to the parent of the changed rows. A change of the whole tree gives no path.
    val parent = event.treePath
    if (parent == null || parent.pathCount == 1) measureAgain()
  }

  private fun measureAgain() {
    TreeUtil.invalidateCacheAndRepaint(tree.ui)
  }

  companion object {
    /**
     * The gap above the row that [path] leads to, as the state of [tree] gives it. The first top-level row and a row
     * below the top level get no gap. A row below an expanded top-level row gets a larger gap.
     */
    fun treeTopInset(tree: JTree, path: TreePath): Int {
      if (!isTopLevelRow(tree, path)) return 0
      val parent = path.parentPath ?: return 0
      val model = tree.model ?: return 0
      val index = model.getIndexOfChild(parent.lastPathComponent, path.lastPathComponent)
      if (index <= 0) return 0
      val previous = parent.pathByAddingChild(model.getChild(parent.lastPathComponent, index - 1))
      return topLevelGap(previousExpanded = tree.isExpanded(previous))
    }

    /** The scaled gap above a top-level row after the first one. [previousExpanded] tells whether the row above is expanded. */
    fun topLevelGap(previousExpanded: Boolean): Int = JBUI.scale(if (previousExpanded) EXPANDED_TOP_LEVEL_GAP else COLLAPSED_TOP_LEVEL_GAP)
  }
}

/** Whether [tree] paints the selection and the hover of a row as a rounded highlight, as `DefaultTreeUI.paint` decides it. */
@ApiStatus.Internal
fun paintsRoundedHighlight(tree: JTree): Boolean =
  ExperimentalUI.isNewUI() && Registry.`is`("ide.experimental.ui.tree.selection") && tree !is PlainSelectionTree
