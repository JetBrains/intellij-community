// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.remotedriver.robot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Point
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** A panel stands for the window, because a headless JVM cannot create a window. */
internal class InputEventsRobotTest {
  private val button = JButton().apply { setBounds(10, 20, 26, 26) }
  private val toolbar = JPanel(null).apply {
    setBounds(1500, 100, 200, 60)
    add(button)
  }
  private val window = JPanel(null).apply {
    setSize(1800, 900)
    add(toolbar)
  }

  private fun windowOf(component: Component): JPanel? = window.takeIf { SwingUtilities.isDescendingFrom(component, it) }

  @Test
  fun `a point of a component is converted to its window`() {
    val (foundWindow, point) = locateInWindow(button, Point(3, 4), ::windowOf)
    assertSame(window, foundWindow)
    assertEquals(Point(1513, 124), point)
  }

  @Test
  fun `the default point is the visible center`() {
    assertEquals(Point(1523, 133), locateInWindow(button, where = null, ::windowOf).second)
  }

  @Test
  fun `a point of the window itself stays the same`() {
    assertEquals(Point(3, 4), locateInWindow(window, Point(3, 4), ::windowOf).second)
  }

  @Test
  fun `a component that the UI thread removes first is refused`() {
    SwingUtilities.invokeLater { toolbar.remove(button) }
    val failure = assertThrows(IllegalStateException::class.java) { locateInWindow(button, where = null, ::windowOf) }
    assertTrue(failure.message!!.contains("is detached from the window"), failure.message)
  }

  @Test
  fun `a removal cannot run between the search for the window and the calculation of the point`() {
    val (_, point) = locateInWindow(button, where = null) { component ->
      windowOf(component).also {
        val removal = Runnable { toolbar.remove(button) }
        // Off the UI thread, the removal would run here and the point would become relative to the button.
        if (SwingUtilities.isEventDispatchThread()) SwingUtilities.invokeLater(removal) else SwingUtilities.invokeAndWait(removal)
      }
    }
    assertEquals(Point(1523, 133), point)
  }
}
