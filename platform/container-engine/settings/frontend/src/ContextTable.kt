// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.platform.containerEngine.settings.shared.EngineContextDto
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.ScreenReader
import org.jetbrains.annotations.Nls
import java.awt.Component
import java.awt.Dimension
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.JTable
import javax.swing.DefaultListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableColumn

/** The number of context rows that the table shows without a scroll bar. */
internal const val CONTEXT_TABLE_MAX_ROWS = 6

/** The width of the endpoint column that the table asks for, in unscaled pixels. The column takes the rest of the width. */
private const val ENDPOINT_PREFERRED_WIDTH = 120

/** The smallest width of the endpoint column, in unscaled pixels. */
private const val ENDPOINT_MIN_WIDTH = 40

/** The widest name column, in unscaled pixels. A longer name gets an ellipsis. */
private const val NAME_MAX_WIDTH = 200

/** The horizontal and the vertical padding of a cell, in unscaled pixels. */
private const val CELL_PADDING = 6

private const val NAME_COLUMN = 0
private const val ENDPOINT_COLUMN = 1
private const val CURRENT_COLUMN = 2
private const val COLUMN_COUNT = 3

/** The smallest width of the name column, in unscaled pixels. A longer name gets an ellipsis and a tooltip. */
private const val NAME_MIN_WIDTH = 40

/**
 * The read-only table of the contexts of an engine.
 *
 * The columns are the name, the endpoint, and the marker on the row of the current context.
 * The marker is the text [currentLabel], for example "Current" or "Default".
 * The current name is bold. The endpoint and the word are grey. The endpoint column takes the rest of the width.
 * A long endpoint gets an ellipsis, and its tooltip shows the whole endpoint.
 * A long name gets an ellipsis too, with its tooltip, so the marker always shows.
 * The table selects nothing, so a row does not suggest an action. A key press does not trap the focus in the table.
 * The table takes the focus only while a screen reader runs, so the screen reader can read the cells.
 * [scrollPane] has no horizontal scroll bar. It is as tall as its rows, up to [CONTEXT_TABLE_MAX_ROWS] rows. More rows scroll vertically.
 */
internal class ContextTable(accessibleName: @Nls String, currentLabel: @Nls String) {
  private val tableModel = ContextTableModel(currentLabel)
  private val table = ContextJBTable(tableModel)
  val scrollPane: JBScrollPane = JBScrollPane(
    table, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
  )

  /** The empty text of the table. It shows while the table has no row. */
  val emptyText: StatusText get() = table.emptyText

  /** The number of rows. */
  val rowCount: Int get() = tableModel.rowCount

  /** The number of rows that the table shows without a scroll bar. */
  val visibleRowCount: Int get() = table.visibleRows

  init {
    table.accessibleContext.accessibleName = accessibleName
    table.autoResizeMode = JTable.AUTO_RESIZE_ALL_COLUMNS
    table.tableHeader = null
    table.setShowGrid(false)
    table.setShowHorizontalLines(false)
    table.intercellSpacing = Dimension(0, 0)
    table.selectionModel = NoSelectionModel()
    table.setDefaultRenderer(Any::class.java, ContextCellRenderer())
    // A keyboard user passes the table with one Tab. The table takes the focus only for a screen reader, which reads the rows.
    table.isFocusable = ScreenReader.isActive()
    table.actionMap.put("selectNextColumnCell", TransferFocusAction(forward = true))
    table.actionMap.put("selectPreviousColumnCell", TransferFocusAction(forward = false))
    table.rowHeight = table.getFontMetrics(table.font).height + 2 * JBUI.scale(CELL_PADDING)
    scrollPane.border = JBUI.Borders.customLine(JBColor.border())
  }

  /** Shows [contexts]. */
  fun update(contexts: List<EngineContextDto>) {
    tableModel.contexts = contexts
    updateColumnWidths()
    scrollPane.revalidate()
    scrollPane.repaint()
  }

  /** Returns the cell component that the table shows for the cell [row], [column]. */
  fun cellComponent(row: Int, column: Int): Component = table.prepareRenderer(table.getCellRenderer(row, column), row, column)

  /** Returns the text of the cell [row], [column]. */
  fun cellText(row: Int, column: Int): String = tableModel.getValueAt(row, column)

  /** Returns the tooltip of the cell [row], [column], or null when the cell has none. */
  fun toolTipAt(row: Int, column: Int): String? = table.toolTipAt(row, column)

  private fun updateColumnWidths() {
    val columns = table.columnModel
    if (columns.columnCount != tableModel.columnCount) return
    val font = JBFont.label().asPlain()
    val bold = font.asBold()
    val nameWidth = tableModel.contexts.maxOfOrNull { context ->
      table.getFontMetrics(if (context.isCurrent) bold else font).stringWidth(context.name)
    } ?: 0
    val currentWidth = if (tableModel.contexts.any { it.isCurrent }) {
      table.getFontMetrics(font).stringWidth(tableModel.getValueAt(tableModel.contexts.indexOfFirst { it.isCurrent }, CURRENT_COLUMN))
    }
    else 0
    val padding = 2 * JBUI.scale(CELL_PADDING)
    columns.getColumn(NAME_COLUMN).apply {
      val width = minOf(nameWidth + padding, JBUI.scale(NAME_MAX_WIDTH))
      minWidth = minOf(width, JBUI.scale(NAME_MIN_WIDTH))
      maxWidth = width
      preferredWidth = width
    }
    fixWidth(columns.getColumn(CURRENT_COLUMN), if (currentWidth == 0) 0 else currentWidth + padding)
    columns.getColumn(ENDPOINT_COLUMN).apply {
      minWidth = JBUI.scale(ENDPOINT_MIN_WIDTH)
      maxWidth = Int.MAX_VALUE
      preferredWidth = JBUI.scale(ENDPOINT_PREFERRED_WIDTH)
    }
  }

  private fun fixWidth(column: TableColumn, width: Int) {
    column.minWidth = width
    column.maxWidth = width
    column.preferredWidth = width
  }

  private inner class ContextJBTable(model: ContextTableModel) : JBTable(model) {
    /** The number of rows that the viewport shows: all rows up to [CONTEXT_TABLE_MAX_ROWS], and at least one. */
    val visibleRows: Int get() = rowCount.coerceIn(1, CONTEXT_TABLE_MAX_ROWS)

    override fun getPreferredScrollableViewportSize(): Dimension = Dimension(preferredSize.width, visibleRows * rowHeight)

    /** Returns the endpoint for the endpoint column, and the name for the name column when the column cuts it. */
    fun toolTipAt(row: Int, column: Int): String? =
      when (column) {
        ENDPOINT_COLUMN -> tableModel.contexts[row].endpoint.takeIf { it.isNotEmpty() }
        NAME_COLUMN -> tableModel.contexts[row].name.takeIf { isNameCut(row) }
        else -> null
      }

    private fun isNameCut(row: Int): Boolean {
      val context = tableModel.contexts[row]
      val font = if (context.isCurrent) JBFont.label().asBold() else JBFont.label().asPlain()
      val available = columnModel.getColumn(NAME_COLUMN).width - 2 * JBUI.scale(CELL_PADDING)
      return getFontMetrics(font).stringWidth(context.name) > available
    }

    override fun getToolTipText(event: MouseEvent): String? {
      val row = rowAtPoint(event.point)
      val column = columnAtPoint(event.point)
      return if (row < 0 || column < 0) null else toolTipAt(row, convertColumnIndexToModel(column))
    }
  }
}

private class ContextTableModel(private val currentLabel: @Nls String) : AbstractTableModel() {
  var contexts: List<EngineContextDto> = emptyList()
    set(value) {
      field = value
      fireTableDataChanged()
    }

  override fun getRowCount(): Int = contexts.size

  override fun getColumnCount(): Int = COLUMN_COUNT

  override fun getValueAt(row: Int, column: Int): String =
    when (column) {
      NAME_COLUMN -> contexts[row].name
      ENDPOINT_COLUMN -> contexts[row].endpoint
      else -> if (contexts[row].isCurrent) currentLabel else ""
    }

  override fun isCellEditable(row: Int, column: Int): Boolean = false
}

private class ContextCellRenderer : DefaultTableCellRenderer() {
  init {
    border = JBUI.Borders.empty(CELL_PADDING)
  }

  override fun getTableCellRendererComponent(
    table: JTable, value: Any?, isSelected: Boolean, hasFocus: Boolean, row: Int, column: Int,
  ): Component {
    super.getTableCellRendererComponent(table, value, false, false, row, column)
    val current = (table.model as ContextTableModel).contexts[row].isCurrent
    foreground = if (column == NAME_COLUMN) table.foreground else UIUtil.getContextHelpForeground()
    font = if (column == NAME_COLUMN && current) JBFont.label().asBold() else JBFont.label().asPlain()
    horizontalAlignment = SwingConstants.LEADING
    border = JBUI.Borders.empty(CELL_PADDING)
    return this
  }
}

/** A selection model that selects nothing. The list of the contexts is information only, so a click must not select a row. */
private class NoSelectionModel : DefaultListSelectionModel() {
  override fun setSelectionInterval(index0: Int, index1: Int) = Unit

  override fun addSelectionInterval(index0: Int, index1: Int) = Unit

  override fun setLeadSelectionIndex(leadIndex: Int) = Unit
}

/** Moves the focus out of the table. A `JTable` keeps the focus on Tab by default and leaves it only on Ctrl+Tab. */
private class TransferFocusAction(private val forward: Boolean) : AbstractAction() {
  override fun actionPerformed(e: ActionEvent) {
    val source = e.source as? Component ?: return
    if (forward) source.transferFocus() else source.transferFocusBackward()
  }
}
