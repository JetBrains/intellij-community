// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.CommonBundle
import com.intellij.icons.AllIcons
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts.ColumnName
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNodeRenderer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.builder.VerticalComponentGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.hover.TableHoverListener
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.treeStructure.treetable.TreeTable
import com.intellij.ui.treeStructure.treetable.TreeTableModel
import com.intellij.util.FontUtil
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.Nls
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JTable
import javax.swing.JTree
import javax.swing.event.ChangeEvent
import javax.swing.event.ListSelectionEvent
import javax.swing.event.TableColumnModelEvent
import javax.swing.event.TableColumnModelListener
import javax.swing.plaf.LayerUI
import javax.swing.table.TableCellRenderer
import javax.swing.tree.DefaultMutableTreeNode

/**
 * Installs the renderers of the Conflicts table: the header color, the file badges with their tooltip, and the inline Accept
 * buttons of the yours and theirs columns.
 */
internal fun MergeConflictsTreeTable.installConflictsRenderers(
  project: Project,
  getFileState: (VirtualFile) -> ConflictFileState?,
  showFlatten: () -> Boolean,
  getSelectedFiles: () -> List<VirtualFile>,
  onAcceptButtonClick: (row: Int, column: Int) -> Unit,
) {
  changeHeaderColor()
  installButtonRenderer(getFileState, getSelectedFiles, onButtonClick = onAcceptButtonClick)
  toolTipTextProvider = { e ->
    getBadgeFileAt(e.point)?.let { getFileState(it)?.changes }?.let {
      VcsBundle.message("multiple.file.iterative.merge.tooltip", it.resolved, it.all)
    }
  }
  createCellRenderer(project, showFlatten) {
    getFileState(it)?.changes?.let { changes ->
      val isModified = changes.resolved > 0
      val text = VcsBundle.message("multiple.file.iterative.merge.files.resolved.changes.count", changes.resolved, changes.all)
      ColoredString(value = text,
                    background = if (isModified) BADGE_MODIFIED_BACKGROUND else BADGE_BACKGROUND,
                    foreground = if (isModified) BADGE_MODIFIED_FOREGROUND else BADGE_FOREGROUND)
    }
  }
}

internal enum class ConflictsNodeType {
  UNRESOLVED,
  RESOLVED
}

internal class ConflictsGroupNode(val type: ConflictsNodeType) : ChangesBrowserNode<ConflictsNodeType>(type) {
  override fun render(renderer: ChangesBrowserNodeRenderer, selected: Boolean, expanded: Boolean, hasFocus: Boolean) {
    renderer.icon = when (type) {
      ConflictsNodeType.RESOLVED -> AllIcons.General.GreenCheckmark
      ConflictsNodeType.UNRESOLVED -> AllIcons.Vcs.Remove
    }
    renderer.append(FontUtil.spaceAndThinSpace() + getTextPresentation(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
    appendCount(renderer)
  }

  override fun getTextPresentation(): String = when (type) {
    ConflictsNodeType.UNRESOLVED -> VcsBundle.message("changes.nodetitle.merge.dialog.unresolved")
    ConflictsNodeType.RESOLVED -> VcsBundle.message("changes.nodetitle.merge.dialog.resolved")
  }

  override fun getCountText(): @Nls String {
    return FontUtil.spaceAndThinSpace() + VcsBundle.message("iterative.merge.files.count", fileCount)
  }

  override fun isLeaf(): Boolean = false
}

private fun TreeTable.changeHeaderColor() {
  val defaultRenderer = tableHeader.defaultRenderer
  tableHeader.defaultRenderer = TableCellRenderer { table, value, isSelected, hasFocus, row, column ->
    defaultRenderer.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column).apply {
      foreground = UIUtil.getLabelInfoForeground()
    }
  }
}

private val BADGE_FOREGROUND = JBColor.namedColor("VersionControl.Merge.Badge.infoForeground", 0x5A5D6B, 0xB4B8BF)
private val BADGE_BACKGROUND = JBColor.namedColor("VersionControl.Merge.Badge.infoBackground",
                                                  JBColor(ColorUtil.withAlpha(Color(0x5A5D6B), 0.16),
                                                          ColorUtil.withAlpha(Color(0xB4B8BF), 0.20)))
private val BADGE_MODIFIED_FOREGROUND = JBColor.namedColor("VersionControl.Merge.Badge.modifiedItemForeground", 0x2E55A3, 0xD1E0FF)
private val BADGE_MODIFIED_BACKGROUND = JBColor.namedColor("VersionControl.Merge.Badge.modifiedItemBackground",
                                                           JBColor(ColorUtil.withAlpha(Color(0x3574F0), 0.16),
                                                                   ColorUtil.withAlpha(Color(0x35538F), 0.8)))

private fun TreeTable.createCellRenderer(
  project: Project,
  showFlattenGetter: () -> Boolean,
  nameDecorator: (VirtualFile) -> ColoredString?,
) {
  tree.cellRenderer = object : ChangesBrowserNodeRenderer(project, showFlattenGetter, false) {

    // The tree of a tree table never has the focus, because the table has it
    override fun calcFocusedState(): Boolean = RenderingUtil.isFocused(tree)

    override fun appendFileName(vFile: VirtualFile?, fileName: @NlsSafe String, color: Color?) {
      super.appendFileName(vFile, fileName, null)
    }

    override fun doPaintFragmentBackground(g: Graphics2D, index: Int, bgColor: Color, x: Int, y: Int, width: Int, height: Int) {
      val yOffset = JBUI.scale(BADGE_VERTICAL_INSET)
      val badgeHeight = height - 2 * yOffset
      g.color = bgColor
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g.fillRoundRect(x, y + yOffset, width, badgeHeight, badgeHeight, badgeHeight)
    }

    override fun customizeCellRenderer(
      tree: JTree,
      value: Any?,
      selected: Boolean,
      expanded: Boolean,
      leaf: Boolean,
      row: Int,
      hasFocus: Boolean,
    ) {
      val virtualFile = (value as? DefaultMutableTreeNode)?.userObject as? VirtualFile
      val extraText = virtualFile?.let(nameDecorator)
      if (extraText != null) {
        setFileNameSuffixAppender {
          val badgeAttrs = SimpleTextAttributes(extraText.background,
                                                extraText.foreground,
                                                null,
                                                SimpleTextAttributes.STYLE_OPAQUE)
          // Pad to get the capsule look without having to worry about horizontal alignment
          append("  ${extraText.value}  ", badgeAttrs, BadgeFragmentTag)
        }
      }

      if (value is ChangesBrowserNode<*>) {
        value.render(tree, this, selected, expanded, hasFocus)
      }
    }
  }
}

/**
 * Returns the file whose badge capsule contains [point], or `null` if no capsule is there.
 */
private fun MergeConflictsTreeTable.getBadgeFileAt(point: Point): VirtualFile? {
  if (getTreeFragmentTagAt(point) !== BadgeFragmentTag) return null
  val row = rowAtPoint(point)
  val rowBounds = getCellRect(row, 0, true)
  val inset = JBUI.scale(BADGE_VERTICAL_INSET)
  if (point.y < rowBounds.y + inset || point.y >= rowBounds.y + rowBounds.height - inset) return null
  return MergeUIUtil.getFileAtRow(this, row)
}

private object BadgeFragmentTag

private data class ColoredString(val value: @Nls String, val background: JBColor, val foreground: JBColor)
private data class ButtonRectKey(val row: Int, val column: Int)

private const val ROW_HEIGHT = 28
private const val MIN_COLUMN_WIDTH = 160
private const val BADGE_VERTICAL_INSET = 6

private fun MergeConflictsTreeTable.installButtonRenderer(
  getFileState: (VirtualFile) -> ConflictFileState?,
  getSelectedFiles: () -> List<VirtualFile>,
  onButtonClick: (row: Int, column: Int) -> Unit,
) {
  // Default is 22, need to make it a tiny bit bigger so the button is nicely shown
  tree.rowHeight = JBUI.scale(ROW_HEIGHT)

  val inlineButtonRects = mutableMapOf<ButtonRectKey, Rectangle>()
  val table = this
  TableHoverListener.DEFAULT.addTo(table)

  val inlineRenderer = InlineButtonRenderer(table,
                                            getFileState,
                                            getSelectedFiles,
                                            inlineButtonRects,
                                            getHoveredRow = { TableHoverListener.getHoveredRow(table) })
  val colCount = table.columnModel.columnCount
  val minColumnWidth = JBUI.scale(MIN_COLUMN_WIDTH)
  if (colCount > 1) table.columnModel.getColumn(1).apply {
    cellRenderer = inlineRenderer
    minWidth = minColumnWidth
  }
  if (colCount > 2) table.columnModel.getColumn(2).apply {
    cellRenderer = inlineRenderer
    minWidth = minColumnWidth
  }

  // Click handler: trigger only if the click is inside the cached button rect
  table.addMouseListener(object : MouseAdapter() {
    override fun mouseClicked(e: MouseEvent) {
      if (!table.isEnabled) return
      val row = table.rowAtPoint(e.point)
      val column = table.columnAtPoint(e.point)

      val cellRect = table.getCellRect(row, column, false)
      val localX = e.x - cellRect.x
      val localY = e.y - cellRect.y
      if (inlineButtonRects[ButtonRectKey(row = row, column = column)]?.contains(localX, localY) == true) {
        onButtonClick(row, column)
      }
    }
  })

  // Cache invalidation on resize (both per-column and whole table) and on data changes
  table.columnModel.addColumnModelListener(object : TableColumnModelListener {
    override fun columnMarginChanged(e: ChangeEvent?) {
      inlineButtonRects.clear()
    }

    override fun columnAdded(e: TableColumnModelEvent?) {
      inlineButtonRects.clear()
    }

    override fun columnRemoved(e: TableColumnModelEvent?) {
      inlineButtonRects.clear()
    }

    override fun columnMoved(e: TableColumnModelEvent?) {
      inlineButtonRects.clear()
    }

    override fun columnSelectionChanged(e: ListSelectionEvent?) { /* no-op */
    }
  })
  table.addComponentListener(object : ComponentAdapter() {
    override fun componentResized(e: ComponentEvent) {
      inlineButtonRects.clear()
    }
  })
  (table.model)?.addTableModelListener { inlineButtonRects.clear() }
}

private class InlineButtonRenderer(
  private val table: MergeConflictsTreeTable,
  private val getFileState: (VirtualFile) -> ConflictFileState?,
  private val getSelectedFiles: () -> List<VirtualFile>,
  private val inlineButtonRects: MutableMap<ButtonRectKey, Rectangle>,
  private val getHoveredRow: () -> Int,
) : TableCellRenderer {

  private lateinit var label: JLabel
  private lateinit var button: JButton
  private val panel = panel {
    row {
      label = label("").component
      button = button(CommonBundle.message("button.accept"), actionListener = {
        // Not working here because the cells are not editable by default,
        // and even when making them editable, it first requires a click to enter edit mode
        // and then another one to actually trigger the button action
      }).applyToComponent {
        putClientProperty(DslComponentProperty.VISUAL_PADDINGS, UnscaledGaps.EMPTY)
        putClientProperty(DslComponentProperty.VERTICAL_COMPONENT_GAP, VerticalComponentGap.NONE)
        putClientProperty("ActionToolbar.smallVariant", true)
      }.component
    }
  }.apply {
    border = JBUI.Borders.emptyLeft(6)
  }

  override fun getTableCellRendererComponent(
    jTable: JTable,
    value: Any?,
    isSelected: Boolean,
    hasFocus: Boolean,
    row: Int,
    column: Int,
  ): Component {
    label.text = value?.toString().orEmpty()

    val hoveredRow = getHoveredRow()
    val someRowHovered = hoveredRow != -1
    val isHovered = hoveredRow == row
    val file = MergeUIUtil.getFileAtRow(jTable, row)
    val fileState = file?.let(getFileState)
    val selectedFiles = getSelectedFiles()
    val showBySelection = selectedFiles.size == 1 && file == selectedFiles.first()

    button.apply {
      // The context menu disables Accept for the same files
      isVisible = fileState != null && !fileState.file.isDirectory && fileState.canAcceptRevision && !fileState.isResolved &&
                  if (someRowHovered) isHovered else showBySelection
      isEnabled = table.isEnabled
    }

    panel.background = RenderingUtil.getBackground(table, isSelected)
    panel.foreground = RenderingUtil.getForeground(table, isSelected)

    panel.doLayout()
    if (button.isVisible) {
      inlineButtonRects[ButtonRectKey(row, column)] = Rectangle(button.bounds)
    }

    return panel
  }
}

internal class DisabledStateLayerUI(private val table: MergeConflictsTreeTable) : LayerUI<JComponent>() {
  override fun paint(g: Graphics, layer: JComponent) {
    super.paint(g, layer)
    if (!table.isEnabled) {
      g.color = JBUI.CurrentTheme.Banner.INFO_BACKGROUND
      GraphicsUtil.paintWithAlpha(g, 0.4f) {
        g.fillRect(0, 0, layer.width, layer.height)
      }
    }
  }
}

/**
 * Returns the columns of the Conflicts table: the file column, then the columns of the merge [session].
 */
internal fun createConflictsColumns(customizer: MergeDialogCustomizer, session: MergeSession): Array<ColumnInfo<*, *>> {
  val columns = ArrayList<ColumnInfo<*, *>>()

  columns.add(object : ColumnInfo<DefaultMutableTreeNode, Any>("") {
    override fun valueOf(node: DefaultMutableTreeNode) = node.userObject
    override fun getColumnClass(): Class<*> = TreeTableModel::class.java
  })

  val mergeInfoColumns = session.mergeInfoColumns
  var customColumnNames = customizer.getColumnNames()
  if (customColumnNames != null && customColumnNames.size != mergeInfoColumns.size) {
    LOG.error("Custom column names ($customColumnNames) don't match default columns (${mergeInfoColumns.contentToString()})")
    customColumnNames = null
  }
  mergeInfoColumns.mapIndexedTo(columns) { index, columnInfo ->
    ColumnInfoAdapter(columnInfo, customColumnNames?.get(index) ?: columnInfo.name)
  }
  return columns.toTypedArray()
}

private class ColumnInfoAdapter(
  private val base: ColumnInfo<Any, Any>,
  private val columnName: @ColumnName String,
) : ColumnInfo<DefaultMutableTreeNode, Any>(columnName) {
  override fun valueOf(node: DefaultMutableTreeNode) = (node.userObject as? VirtualFile)?.let { base.valueOf(it) }
  override fun getMaxStringValue() = base.maxStringValue
  override fun getAdditionalWidth() = base.additionalWidth
  override fun getTooltipText() = base.tooltipText ?: columnName
}

private val LOG = logger<MultipleFileMergePanel>()
