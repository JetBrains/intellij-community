// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components.selection

import androidx.compose.runtime.Composable
import com.intellij.ui.table.JBTable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.annotations.AutoResizeMode
import org.jetbrains.compose.swing.annotations.SelectionMode
import org.jetbrains.compose.swing.components.selection.TableContentScope
import org.jetbrains.compose.swing.components.selection.TableScope
import org.jetbrains.compose.swing.components.selection.TableState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.SwingComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.RowFilter
import javax.swing.table.TableModel
import org.jetbrains.compose.swing.components.selection.Table as ComposeSwingTable

/** A Compose Swing table backed by the IDE's [JBTable]. */
@Composable
@ApiStatus.Experimental
public fun <R> Table(
  rows: List<R>,
  columns: TableScope<R>.() -> Unit,
  modifier: SwingModifier = SwingModifier,
  style: SwingStyle<SwingComponentStyleScope> = SwingStyle,
  state: TableState? = null,
  @SelectionMode selectionMode: Int = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION,
  sortable: Boolean = false,
  rowFilter: RowFilter<in TableModel, in Int>? = null,
  rowHeight: Int? = null,
  @AutoResizeMode autoResizeMode: Int = JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS,
  fillsViewportHeight: Boolean = false,
  content: (@Composable TableContentScope.() -> Unit)? = null,
) {
  ComposeSwingTable(
    factory = { JBTable() },
    rows = rows,
    columns = columns,
    state = state,
    modifier = modifier,
    style = style,
    selectionMode = selectionMode,
    sortable = sortable,
    rowFilter = rowFilter,
    rowHeight = rowHeight,
    autoResizeMode = autoResizeMode,
    fillsViewportHeight = fillsViewportHeight,
    content = content,
  )
}