// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.remotedriver.robot

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseEvent.BUTTON1
import java.awt.event.MouseEvent.BUTTON3
import java.awt.event.MouseEvent.MOUSE_CLICKED
import java.awt.event.MouseEvent.MOUSE_PRESSED
import java.awt.event.MouseEvent.MOUSE_RELEASED
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities

internal class ClickObservationTest {
  private val target = JButton("Cancel")
  private val point = Point(105, 105)
  private val window = JPanel()
  private var showing = true
  private var underPoint: Component? = target
  private var overDnDSelection = false

  private fun observe(component: Component = target, count: Int = 1, strict: Boolean = false, button: Int = BUTTON1) =
    ClickObservation(component, point, button, count, strict, { underPoint }, { overDnDSelection }, { showing })

  private fun ClickObservation.send(
    id: Int, source: Component = target, button: Int = BUTTON1, count: Int = 1, x: Int = point.x, popupTrigger: Boolean = false,
  ) {
    eventDispatched(MouseEvent(source, id, 1, 0, 5, 5, x, point.y, count, popupTrigger, button))
  }

  /** Dispatches the event through the queue. A null [recipient] means that the IDE consumes the event. */
  private fun ClickObservation.dispatch(id: Int, recipient: Component? = target) {
    val event = queueEvent(id)
    queueDispatchStarted(event)
    if (recipient != null) send(id, recipient)
    queueDispatchFinished(event)
  }

  private fun queueEvent(id: Int) = MouseEvent(window, id, 1, 0, 105, 105, point.x, point.y, 1, false, BUTTON1)

  private fun ClickObservation.warning(): String = mutableListOf<String>().also { verify(false, it::add) }.single()

  @Test
  fun `the parent of a button cannot confirm delivery to the button`() {
    val parent = JPanel().apply { add(target) }
    val click = observe()
    click.send(MOUSE_PRESSED, parent)
    click.send(MOUSE_RELEASED, parent)
    assertFalse(click.delivered)
    assertTrue(click.missed)
    val failure = assertThrows(IllegalStateException::class.java) { click.verify(false) { error("Unexpected warning") } }
    assertTrue(failure.message!!.contains("MOUSE_RELEASED"))
  }

  @Test
  fun `a press can remove the component before its release`() {
    val panel = JPanel().apply { add(target) }
    val click = observe()
    click.send(MOUSE_PRESSED)
    panel.remove(target)
    showing = false
    click.send(MOUSE_RELEASED, panel)
    assertTrue(click.delivered)
    assertFalse(click.missed)
  }

  @Test
  fun `the press confirms the click when the target is gone after it`() {
    val click = observe()
    click.dispatch(MOUSE_PRESSED)
    showing = false
    click.confirmIfTargetGone()
    assertTrue(click.delivered)
  }

  @Test
  fun `a press without a release cannot confirm the click while the target is showing`() {
    val click = observe()
    click.dispatch(MOUSE_PRESSED)
    click.confirmIfTargetGone()
    assertFalse(click.delivered)
    assertFalse(click.missed)
  }

  @Test
  fun `a strict click stops when the target is gone after the press`() {
    val click = observe(strict = true)
    click.send(MOUSE_PRESSED)
    showing = false
    click.send(MOUSE_RELEASED, window)
    assertTrue(click.delivered)
  }

  @Test
  fun `the IDE cannot confirm a click that it consumes over the target`() {
    val click = observe()
    click.dispatch(MOUSE_PRESSED, recipient = null)
    click.dispatch(MOUSE_RELEASED, recipient = null)
    assertFalse(click.delivered)
    assertFalse(click.missed)
    val warning = click.warning()
    assertTrue(warning.contains("Could not confirm the click on javax.swing.JButton@"))
    assertTrue(warning.contains("An IDE event dispatcher consumed the press. The point is over javax.swing.JButton@"))
    assertTrue(warning.contains("[Cancel]"))
    assertThrows(IllegalStateException::class.java) { click.verify(true) { error("Unexpected warning") } }
  }

  @Test
  fun `the target cannot complete a click after the IDE consumes the press`() {
    val click = observe()
    click.dispatch(MOUSE_PRESSED, recipient = null)
    click.dispatch(MOUSE_RELEASED)
    click.send(MOUSE_CLICKED)
    assertFalse(click.delivered)
    assertFalse(click.missed)
    assertTrue(click.warning().contains("An IDE event dispatcher consumed the press"))
  }

  @Test
  fun `a press that the IDE consumes cannot confirm the click when the target is gone`() {
    val click = observe()
    click.dispatch(MOUSE_PRESSED, recipient = null)
    showing = false
    click.confirmIfTargetGone()
    assertFalse(click.delivered)
    assertTrue(click.warning().contains("An IDE event dispatcher consumed the press"))
  }

  @Test
  fun `the IDE can consume the release after the press reaches the target`() {
    val click = observe()
    click.dispatch(MOUSE_PRESSED)
    click.dispatch(MOUSE_RELEASED, recipient = null)
    click.send(MOUSE_CLICKED)
    assertFalse(click.delivered)
    assertTrue(click.warning().contains("An IDE event dispatcher consumed the release. The point is over javax.swing.JButton@"))
  }

  @Test
  fun `the glass pane can handle a press and a release over a DnD selection`() {
    overDnDSelection = true
    val click = observe()
    val press = queueEvent(MOUSE_PRESSED)
    click.queueDispatchStarted(press)
    click.eventDispatched(press)
    click.dispatch(MOUSE_RELEASED, recipient = null)
    click.send(MOUSE_CLICKED)
    assertTrue(click.delivered)
  }

  @Test
  fun `the target cannot complete a click after the IDE consumes the press over a DnD selection`() {
    overDnDSelection = true
    val click = observe()
    click.dispatch(MOUSE_PRESSED, recipient = null)
    click.dispatch(MOUSE_RELEASED, recipient = null)
    click.send(MOUSE_CLICKED)
    assertFalse(click.delivered)
    assertTrue(click.warning().contains("An IDE event dispatcher consumed the press"))
  }

  @Test
  fun `the glass pane cannot confirm a click without the clicked event`() {
    overDnDSelection = true
    val click = observe()
    val press = queueEvent(MOUSE_PRESSED)
    click.queueDispatchStarted(press)
    click.eventDispatched(press)
    click.dispatch(MOUSE_RELEASED, recipient = null)
    assertFalse(click.delivered)
    assertFalse(click.missed)
  }

  @Test
  fun `the reason names the first component with mouse listeners under the point`() {
    val other = JPanel().apply {
      name = "Other"
      addMouseListener(object : MouseAdapter() {})
    }
    underPoint = JLabel().apply { name = "Text" }.also { other.add(it) }
    val click = observe()
    click.dispatch(MOUSE_PRESSED, recipient = null)
    assertTrue(click.warning().contains("consumed the press. The point is over javax.swing.JPanel@"))
    assertTrue(click.warning().contains("[Other]"))
  }

  @Test
  fun `a higher click count confirms a single click`() {
    val click = observe()
    click.send(MOUSE_PRESSED, count = 2)
    click.send(MOUSE_RELEASED, count = 2)
    assertTrue(click.delivered)
  }

  @Test
  fun `a lower click count cannot confirm a double click`() {
    val click = observe(count = 2)
    click.send(MOUSE_PRESSED, count = 1)
    click.send(MOUSE_RELEASED, count = 1)
    assertFalse(click.delivered)
  }

  @Test
  fun `a late copy of the first release on the target keeps the second press`() {
    val header = JPanel().apply {
      addMouseListener(object : MouseAdapter() {})
      add(target)
    }
    val click = observe(header, count = 2)
    click.send(MOUSE_PRESSED, count = 1)
    click.send(MOUSE_RELEASED, count = 1)
    click.send(MOUSE_PRESSED, count = 2)
    click.send(MOUSE_RELEASED, header, count = 1)
    click.send(MOUSE_RELEASED, count = 2)
    assertTrue(click.delivered)
  }

  @Test
  fun `a release on the target completes an ordinary click`() {
    val click = observe()
    click.send(MOUSE_PRESSED)
    click.send(MOUSE_RELEASED)
    assertTrue(click.delivered)
  }

  @Test
  fun `a release on a table confirms a press that the table reposts to its cell editor`() {
    val table = JTable()
    val editor = JTextField()
    table.add(editor)
    val click = observe(table)
    click.send(MOUSE_PRESSED, table)
    click.send(MOUSE_PRESSED, editor)
    click.send(MOUSE_RELEASED, table)
    click.send(MOUSE_RELEASED, editor)
    click.verify(true) { error("Unexpected warning: $it") }
    assertTrue(click.delivered)
    assertFalse(click.missed)
  }

  @Test
  fun `a menu opened by the right press can receive the release`() {
    val parent = JPanel().apply { add(target) }
    val menu = JPopupMenu().apply { invoker = parent }
    val click = observe(button = BUTTON3)
    click.releaseInMenu(menu)
    assertTrue(click.delivered)
  }

  @Test
  fun `a menu that was open before the press cannot confirm the click`() {
    val menu = JPopupMenu().apply { invoker = target }
    val click = observe(button = BUTTON3)
    click.releaseInMenu(menu, menuAlreadyOpen = true)
    assertFalse(click.delivered)
  }

  @Test
  fun `a release in a new menu cannot confirm a press without a popup trigger`() {
    val menu = JPopupMenu().apply { invoker = target }
    val click = observe(button = BUTTON3)
    click.releaseInMenu(menu, popupTrigger = false)
    assertFalse(click.delivered)
  }

  private fun ClickObservation.releaseInMenu(menu: JPopupMenu, menuAlreadyOpen: Boolean = false, popupTrigger: Boolean = true) {
    val item = menu.add("Customize Toolbar")
    val path = arrayOf(menu)
    SwingUtilities.invokeAndWait {
      val selection = MenuSelectionManager.defaultManager()
      try {
        if (menuAlreadyOpen) selection.selectedPath = path
        send(MOUSE_PRESSED, button = BUTTON3, popupTrigger = popupTrigger)
        if (!menuAlreadyOpen) selection.selectedPath = path
        send(MOUSE_RELEASED, item, button = BUTTON3)
      }
      finally {
        selection.clearSelectedPath()
      }
    }
  }

  /** An earlier AWT listener runs a nested event loop in the dispatch of the press, so the release and the clicked event come first. */
  private fun ClickObservation.pressWithNestedLoop(pressRecipient: Component = target, pressAfterDispatch: Boolean = false) {
    val press = queueEvent(MOUSE_PRESSED)
    queueDispatchStarted(press)
    dispatch(MOUSE_RELEASED)
    send(MOUSE_CLICKED)
    if (pressAfterDispatch) queueDispatchFinished(press)
    send(MOUSE_PRESSED, pressRecipient)
    queueDispatchFinished(press)
  }

  @Test
  fun `a press after its nested release and clicked event confirms the click`() {
    for (strict in listOf(false, true)) {
      val click = observe(strict = strict)
      click.pressWithNestedLoop()
      assertTrue(click.delivered, "strict=$strict")
    }
  }

  @Test
  fun `a press after the end of its queue dispatch cannot confirm an earlier release`() {
    val click = observe()
    click.pressWithNestedLoop(pressAfterDispatch = true)
    assertFalse(click.delivered)
  }

  @Test
  fun `a press on another component cannot confirm the nested release on the target`() {
    val click = observe()
    click.pressWithNestedLoop(pressRecipient = JButton("OK"))
    assertFalse(click.delivered)
  }

  @Test
  fun `a strict click waits for the clicked event`() {
    val click = observe(strict = true)
    click.send(MOUSE_PRESSED)
    click.send(MOUSE_RELEASED)
    assertFalse(click.delivered)
    click.send(MOUSE_CLICKED)
    assertTrue(click.delivered)
  }

  @Test
  fun `a component without listeners delegates the click to its parent`() {
    val label = JLabel()
    target.add(label)
    val click = observe(label, strict = true)
    click.send(MOUSE_CLICKED)
    assertTrue(click.delivered)
    assertTrue(label.mouseListeners.isEmpty())
  }

  @Test
  fun `a child can receive an ordinary click`() {
    val panel = JPanel().apply { add(target) }
    val click = observe(panel)
    click.send(MOUSE_CLICKED)
    assertTrue(click.delivered)
  }

  @Test
  fun `an ancestor beyond the mouse recipient cannot confirm a click`() {
    val label = JLabel()
    val panel = JPanel().apply {
      addMouseWheelListener {}
      add(label)
    }
    target.add(panel)
    val click = observe(label)
    click.send(MOUSE_PRESSED, target)
    click.send(MOUSE_RELEASED, target)
    assertTrue(click.missed)
  }

  @Test
  fun `other gestures cannot confirm a double click`() {
    val click = observe(count = 2)
    click.send(MOUSE_CLICKED, count = 1)
    click.send(MOUSE_CLICKED, button = BUTTON3, count = 2)
    click.send(MOUSE_CLICKED, count = 2, x = 5)
    assertFalse(click.delivered)
    assertFalse(click.missed)
    click.send(MOUSE_CLICKED, count = 2)
    assertTrue(click.delivered)
  }

  @Test
  fun `a rounded screen point confirms the click`() {
    val click = observe()
    click.send(MOUSE_PRESSED, x = point.x + 1)
    click.send(MOUSE_RELEASED, x = point.x - 2)
    assertTrue(click.delivered)
  }

  @Test
  fun `a point outside the tolerance cannot confirm the click`() {
    val click = observe()
    click.send(MOUSE_PRESSED, x = point.x + 3)
    click.send(MOUSE_RELEASED, x = point.x + 3)
    assertFalse(click.delivered)
    assertFalse(click.missed)
  }

  @Test
  fun `missing events leave the delivery unknown`() {
    val click = observe()
    assertFalse(click.delivered)
    assertFalse(click.missed)
    val warnings = mutableListOf<String>()
    click.verify(false, warnings::add)
    assertTrue(warnings.single().contains("No matching press reached the IDE event queue"))
    assertTrue(warnings.single().contains("another window is on top, or the IDE does not have the OS focus"))
    assertTrue(warnings.single().contains("Last event of each type: none"))
    assertTrue(warnings.single().contains("Last queue event of each type: none"))
    assertThrows(IllegalStateException::class.java) { click.verify(true, warnings::add) }
  }

  @Test
  fun `a modal context that opens after the press confirms the click`() {
    val click = observe()
    click.dispatch(MOUSE_PRESSED)
    click.beforeModalityStateChanged(true, Any())
    click.verify(true) { error("Unexpected warning: $it") }
    assertTrue(click.delivered)
    assertFalse(click.missed)
    val reason = click.modalConfirmation!!
    assertTrue(reason.contains("Confirmed the click on javax.swing.JButton@"))
    assertTrue(reason.contains("the modal context of java.lang.Object opened"))
  }

  @Test
  fun `a modal context before the press cannot confirm the click`() {
    val click = observe()
    click.beforeModalityStateChanged(true, Any())
    click.dispatch(MOUSE_PRESSED)
    assertFalse(click.delivered)
    assertNull(click.modalConfirmation)
    assertThrows(IllegalStateException::class.java) { click.verify(true) { error("Unexpected warning") } }
  }

  @Test
  fun `a modal context cannot confirm a strict click`() {
    val click = observe(strict = true)
    click.dispatch(MOUSE_PRESSED)
    click.beforeModalityStateChanged(true, Any())
    assertFalse(click.delivered)
    assertNull(click.modalConfirmation)
  }
}
