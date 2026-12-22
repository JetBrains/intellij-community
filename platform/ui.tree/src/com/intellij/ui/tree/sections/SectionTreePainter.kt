// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree.sections

import com.intellij.ide.ui.UISettings
import com.intellij.ui.tree.ui.Control
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import java.awt.Component
import java.awt.Graphics
import javax.swing.UIManager

/** The size of the leading icon of a row, not scaled. */
@ApiStatus.Internal
const val SECTION_TREE_ROW_ICON_SIZE: Int = 16

/** The gap between the leading icon and the label of a row, not scaled. */
@ApiStatus.Internal
const val SECTION_TREE_ICON_TEXT_GAP: Int = 4

/** The left inset of each row, not scaled. So the chevron of a row does not touch the edge of the row selection. */
private const val ROW_LEFT_INSET = 8

/**
 * The tree painter of a section tree: the Agent Sessions tree of Air and the Workspace tree of JetBrains Focus.
 *
 * By default, the painter uses one fixed geometry. So the platform `Tree.leftChildIndent`, `Tree.rightChildIndent`, and the compact
 * indent setting do not change it. Each row starts with a scaled 8px inset. Its chevron follows the inset and its indent,
 * and its leading icon follows the chevron after one icon slot and the icon-label gap. A row that cannot expand keeps the
 * chevron slot empty, so its icon stays in the column of the icon of an expandable row. One indent level is the distance
 * from the chevron to the icon. So the chevron of a child row stands below the icon of its parent row, and the icon of
 * the child row stands below the label of its parent row.
 *
 * Two looks share this geometry:
 * - The sections look, while [classic] gives `false`. A top-level row is a section header. While
 *   [collapseTopLevelChildIndent] gives `true`, a row below the top level loses one indent level, so a child row of a
 *   section header starts in the column of the header.
 * - The classic look, while [classic] gives `true`. Each expandable row shows the platform chevron in its gutter. The
 *   painter paints the indent guides while the platform setting is on. A guide runs through the chevron column of each
 *   ancestor row.
 *
 * While [topLevelChevronOnHover] gives `true`, a top-level row has no chevron slot. Its icon starts at the row inset, and
 * the renderer shows the chevron in place of the icon while the pointer hovers the row, see [topLevelRowHoverChevron].
 * While [topLevelRowsReserveChevronSlot] gives `false`, no top-level row can expand. A top-level row then has no chevron
 * slot either, so a flat list starts its icons at the row inset.
 *
 * While [followsIndentSettings] is `true`, the compact indent setting makes each indent level narrower, and both looks
 * paint the indent guides while the platform setting is on.
 *
 * A row can carry its own indent level and top inset in a [SectionTreeRowControl]. Without it, the depth of the row gives
 * the indent level. The painter reads each function for each layout and each paint.
 */
@ApiStatus.Internal
class SectionTreePainter(
  private val classic: () -> Boolean,
  private val collapseTopLevelChildIndent: () -> Boolean = { true },
  private val topLevelChevronOnHover: () -> Boolean = { false },
  private val topLevelRowsReserveChevronSlot: () -> Boolean = { true },
  private val followsIndentSettings: Boolean = false,
) : Control.Painter {
  private val inset: Int get() = JBUI.scale(ROW_LEFT_INSET)
  private val slot: Int get() = JBUI.scale(SECTION_TREE_ROW_ICON_SIZE)

  /** The distance from the chevron of a row to its leading icon: one icon slot and the icon-label gap. */
  private val iconOffset: Int get() = slot + JBUI.scale(SECTION_TREE_ICON_TEXT_GAP)

  /** The width of one indent level: [iconOffset], or half an icon slot for compact indents. */
  private val indentStep: Int
    get() = if (followsIndentSettings && UISettings.instanceOrNull?.compactTreeIndents == true) slot / 2 else iconOffset

  /** The 0-based indent level of the row. */
  private fun levelOf(control: Control, depth: Int): Int {
    if (control is SectionTreeRowControl) return control.indentLevel
    val collapse = !classic() && collapseTopLevelChildIndent()
    val effectiveDepth = if (collapse && depth > TOP_LEVEL_ROW_DEPTH) depth - 1 else depth
    return (effectiveDepth - 1).coerceAtLeast(0)
  }

  /** The x of the chevron of a row at the indent [level], relative to the row area. */
  private fun chevronX(level: Int): Int = level * indentStep + inset

  /** Whether the row at [depth] is a top-level row without a chevron slot. */
  private fun hasNoChevronSlot(depth: Int): Boolean {
    return depth == TOP_LEVEL_ROW_DEPTH && (topLevelChevronOnHover() || !topLevelRowsReserveChevronSlot())
  }

  override fun getControlOffset(control: Control, depth: Int, leaf: Boolean): Int {
    if (hasNoChevronSlot(depth) || leaf || depth <= 0) return -1
    return chevronX(levelOf(control, depth))
  }

  override fun getRendererOffset(control: Control, depth: Int, leaf: Boolean): Int {
    if (depth < 0) return -1
    if (hasNoChevronSlot(depth)) return inset
    return chevronX(levelOf(control, depth)) + iconOffset
  }

  override fun paint(
    c: Component,
    g: Graphics,
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    control: Control,
    depth: Int,
    leaf: Boolean,
    expanded: Boolean,
    selected: Boolean,
  ) {
    if (hasNoChevronSlot(depth) || depth <= 0) return
    val level = levelOf(control, depth)
    if (paintsIndentGuides()) paintIndentGuides(g, x, y, height, control, level, leaf, expanded)
    if (leaf) return
    // The chevron centers in the row below the top inset, as the renderer centers its content.
    val topInset = (control as? SectionTreeRowControl)?.topInset ?: 0
    control.paint(c, g, x + chevronX(level), y + topInset, slot, height - topInset, expanded, selected)
  }

  private fun paintsIndentGuides(): Boolean {
    if (!classic() && !followsIndentSettings) return false
    return UIManager.getBoolean("Tree.paintLines") || UISettings.instanceOrNull?.showTreeIndentGuides == true
  }

  /**
   * Paints a guide through the chevron column of each ancestor row of a row at the indent [level]. An expanded row also
   * paints its own guide below its chevron, so the guide of its child rows starts there, as the platform painter does.
   */
  private fun paintIndentGuides(g: Graphics, x: Int, y: Int, height: Int, control: Control, level: Int, leaf: Boolean, expanded: Boolean) {
    val ownGuide = !leaf && expanded
    if (level == 0 && !ownGuide) return
    g.color = Control.Painter.LINE_COLOR
    for (ancestorLevel in 0 until level) {
      paintIndentGuide(g, x + chevronX(ancestorLevel), y, height)
    }
    if (!ownGuide) return
    val belowChevron = (height - control.height) / 2
    if (belowChevron > 0) paintIndentGuide(g, x + chevronX(level), y + height - belowChevron, belowChevron)
  }

  private fun paintIndentGuide(g: Graphics, chevronX: Int, y: Int, height: Int) {
    val lineX = chevronX + slot / 2
    g.drawLine(lineX, y, lineX, y + height - 1)
  }
}

/**
 * The tree control of one row of a section tree. It paints the chevron of [chevron].
 *
 * [indentLevel] is the 0-based indent level of the row, which [SectionTreePainter] turns into geometry. A tree whose
 * header rows can stand at any depth gives it, because only the path of the row tells how many header rows are above
 * it. [topInset] is the blank space above the row. The chevron centers in the row below that space.
 */
@ApiStatus.Internal
class SectionTreeRowControl(
  private val chevron: Control,
  @JvmField val indentLevel: Int,
  @JvmField val topInset: Int,
) : Control by chevron
