// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.components

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import javax.swing.JPanel
import javax.swing.JScrollBar

@TestApplication
internal class ScrollableTablesExtensionTest {
  @Test
  fun `a table wider than the pane scrolls with shift and the wheel over the table`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = pane("<p>Before</p>$WIDE_TABLE")
      layOutAndPaint(pane)
      val bar = pane.scrollBars().single()
      val text = pane.document.getText(0, pane.document.length)
      val cell = pane.modelToView2D(text.indexOf("Value1")).bounds.location
      val paragraph = pane.modelToView2D(text.indexOf("Before")).bounds.location

      assertThat(pane.width).isEqualTo(PANE_WIDTH)
      assertThat(bar.isVisible).isTrue()

      pane.dispatchEvent(wheel(pane, paragraph, InputEvent.SHIFT_DOWN_MASK))
      assertThat(bar.value).describedAs("a wheel outside the table does not scroll it").isZero()

      pane.dispatchEvent(wheel(pane, cell, InputEvent.SHIFT_DOWN_MASK))
      assertThat(bar.value).describedAs("Shift with the wheel over a cell scrolls the table").isGreaterThan(0)
    }

  @Test
  fun `the pane passes a wheel without shift to its parent`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = pane(WIDE_TABLE)
    val events = mutableListOf<MouseWheelEvent>()
    JPanel(null).apply {
      add(pane)
      addMouseWheelListener { events.add(it) }
    }
    layOutAndPaint(pane)
    val bar = pane.scrollBars().single()
    val text = pane.document.getText(0, pane.document.length)
    val cell = pane.modelToView2D(text.indexOf("Value1")).bounds.location

    pane.dispatchEvent(wheel(pane, cell, 0))

    assertThat(bar.value).isZero()
    assertThat(events).hasSize(1)
  }

  @Test
  fun `a table that fits the pane has no scroll bar`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = pane("<table><tr><th>Name</th><th>Value</th></tr><tr><td>key</td><td>value</td></tr></table>")
    layOutAndPaint(pane)

    assertThat(pane.scrollBars().single().isVisible).isFalse()
  }

  private fun pane(body: String): JBHtmlPane =
    JBHtmlPane(
      JBHtmlPaneStyleConfiguration.builder().build(),
      JBHtmlPaneConfiguration.builder().extensions(ScrollableTablesExtension()).build(),
    ).apply {
      text = "<html><body>$body</body></html>"
    }

  private fun layOutAndPaint(pane: JBHtmlPane) {
    pane.setSize(PANE_WIDTH, Int.MAX_VALUE / 2)
    pane.setSize(PANE_WIDTH, pane.preferredSize.height)
    val graphics = BufferedImage(pane.width, pane.height, BufferedImage.TYPE_INT_ARGB).createGraphics()
    try {
      pane.paint(graphics)
    }
    finally {
      graphics.dispose()
    }
  }

  private fun wheel(pane: JBHtmlPane, point: Point, modifiers: Int): MouseWheelEvent =
    MouseWheelEvent(pane, MouseWheelEvent.MOUSE_WHEEL, 0, modifiers, point.x, point.y, 0, false,
                    MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1)

  private fun Container.scrollBars(): List<JScrollBar> = components.flatMap { child: Component ->
    when (child) {
      is JScrollBar -> listOf(child)
      is Container -> child.scrollBars()
      else -> emptyList()
    }
  }

  private companion object {
    const val PANE_WIDTH = 320

    val WIDE_TABLE = "<table><tr>" + (1..10).joinToString("") { "<th>Column$it</th>" } + "</tr><tr>" +
                     (1..10).joinToString("") { "<td>Value$it</td>" } + "</tr></table>"
  }
}
