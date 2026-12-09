// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.application.UI
import com.intellij.platform.containerEngine.settings.shared.EngineContextDto
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.ScreenReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.event.MouseEvent
import javax.swing.JLabel
import javax.swing.JScrollPane

@TestApplication
class ContextTableTest {
  private val endpoint = "npipe:////./pipe/dockerDesktopLinuxEngine"

  private fun contexts(count: Int) =
    List(count) { index -> EngineContextDto("context-$index", "unix:///run/$index.sock", isCurrent = index == count - 1) }

  private fun ContextTable.layOut(width: Int, height: Int = JBUI.scale(400)) {
    scrollPane.setSize(width, height)
    fun layOut(component: Component) {
      component.doLayout()
      (component as? java.awt.Container)?.components?.forEach(::layOut)
    }
    layOut(scrollPane)
  }

  private val ContextTable.table: JBTable get() = UIUtil.findComponentOfType(scrollPane, JBTable::class.java)!!

  @Test
  fun `the current row has a bold name and the word Current, and the endpoint is grey`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val table = ContextTable("Contexts", "Current")
      table.update(listOf(EngineContextDto("default", "unix:///x", false), EngineContextDto("desktop-linux", endpoint, true)))
      fun label(row: Int, column: Int) = table.cellComponent(row, column) as JLabel
      listOf(
        label(0, 0).font.isBold, label(1, 0).font.isBold,
        label(1, 0).text, label(1, 1).text, label(1, 2).text, label(0, 2).text,
        label(1, 1).foreground == label(1, 0).foreground,
        label(1, 2).foreground == label(1, 1).foreground,
      )
    }
    assertEquals(listOf(false, true, "desktop-linux", endpoint, "Current", "", false, true), result)
  }

  @Test
  fun `the tooltip of the endpoint is the whole endpoint and the other cells have none`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val table = ContextTable("Contexts", "Current")
      table.update(listOf(EngineContextDto("desktop-linux", endpoint, true), EngineContextDto("none", "", false)))
      table.layOut(JBUI.scale(300))
      val jbTable = table.table
      fun tip(row: Int, column: Int): String? {
        val cell = jbTable.getCellRect(row, column, false)
        val event = MouseEvent(jbTable, MouseEvent.MOUSE_MOVED, 0, 0, cell.centerX.toInt(), cell.centerY.toInt(), 0, false)
        return jbTable.getToolTipText(event)
      }
      listOf(tip(0, 1), tip(0, 0), tip(0, 2), tip(1, 1), table.toolTipAt(0, 1))
    }
    assertEquals(listOf(endpoint, null, null, null, endpoint), result)
  }

  @Test
  fun `the table is as tall as its rows up to six rows and then scrolls vertically only`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      List(9) { count ->
        val table = ContextTable("Contexts", "Current")
        table.update(contexts(count))
        table.visibleRowCount to table.table.preferredScrollableViewportSize.height / table.table.rowHeight
      }
    }
    assertEquals(listOf(1, 1, 2, 3, 4, 5, 6, 6, 6), result.map { it.first })
    assertEquals(result.map { it.first }, result.map { it.second })
  }

  @Test
  fun `the table has no horizontal scroll bar and cuts a long endpoint at a narrow width`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val table = ContextTable("Contexts", "Current")
      table.update(listOf(EngineContextDto("desktop-linux", endpoint.repeat(4), true)) + contexts(8))
      table.layOut(JBUI.scale(260), table.scrollPane.preferredSize.height)
      val jbTable = table.table
      listOf(
        table.scrollPane.horizontalScrollBarPolicy == JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
        table.scrollPane.horizontalScrollBar.isVisible,
        jbTable.width <= table.scrollPane.viewport.width,
        jbTable.columnModel.getColumn(1).width < jbTable.getFontMetrics(jbTable.font).stringWidth(endpoint.repeat(4)),
        table.scrollPane.verticalScrollBar.isVisible,
      )
    }
    assertEquals(listOf(true, false, true, true, true), result)
  }

  @Test
  fun `the table has no selection and the cells are read-only`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val table = ContextTable("Contexts", "Current")
      table.update(contexts(3))
      val jbTable = table.table
      jbTable.changeSelection(1, 0, false, false)
      jbTable.setRowSelectionInterval(1, 1)
      listOf(jbTable.selectedRow, jbTable.isCellEditable(1, 1), jbTable.accessibleContext.accessibleName)
    }
    assertEquals(listOf(-1, false, "Contexts"), result)
  }

  @Test
  fun `the table shows the empty text while it has no row`(): Unit = timeoutRunBlocking {
    val lines = withContext(Dispatchers.UI) {
      val table = ContextTable("Contexts", "Current")
      table.emptyText.text = "No system connection."
      table.update(emptyList())
      assertEquals(0, table.rowCount)
      table.emptyText.wrappedFragmentsIterable.map { it.toString() }
    }
    assertEquals(listOf("No system connection."), lines)
  }

  @Test
  fun `a long name at a narrow width gets an ellipsis and a tooltip and the marker stays`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val table = ContextTable("Contexts", "Current")
      val longName = "a-context-with-a-very-long-name-".repeat(5)
      table.update(listOf(EngineContextDto(longName, endpoint, true), EngineContextDto("short", endpoint, false)))
      table.layOut(JBUI.scale(260), table.scrollPane.preferredSize.height)
      val jbTable = table.table
      val columns = jbTable.columnModel
      val current = jbTable.getCellRect(0, 2, false)
      listOf(
        columns.getColumn(0).width < jbTable.getFontMetrics(jbTable.font).stringWidth(longName),
        table.toolTipAt(0, 0) == longName,
        table.toolTipAt(1, 0),
        current.x + current.width <= table.scrollPane.viewport.width,
        columns.getColumn(2).width >= jbTable.getFontMetrics(jbTable.font).stringWidth("Current"),
      )
    }
    assertEquals(listOf(true, true, null, true, true), result)
  }

  @Test
  fun `the table gives the marker text of its provider`(): Unit = timeoutRunBlocking {
    val text = withContext(Dispatchers.UI) {
      val table = ContextTable("System connections", "Default")
      table.update(listOf(EngineContextDto("podman-machine-default", "ssh://x", true)))
      table.cellText(0, 2)
    }
    assertEquals("Default", text)
  }

  @Test
  fun `a key press does not trap the focus, and only a screen reader makes the table focusable`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val inactive = ContextTable("Contexts", "Current")
      val wasActive = ScreenReader.isActive()
      ScreenReader.setActive(true)
      val active = try {
        ContextTable("Contexts", "Current")
      }
      finally {
        ScreenReader.setActive(wasActive)
      }
      listOf(
        inactive.table.isFocusable, active.table.isFocusable,
        active.table.actionMap.get("selectNextColumnCell").javaClass.simpleName,
        active.table.actionMap.get("selectPreviousColumnCell").javaClass.simpleName,
      )
    }
    assertEquals(listOf(false, true, "TransferFocusAction", "TransferFocusAction"), result)
  }

}
