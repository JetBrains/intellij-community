package com.intellij.terminal.tests.reworked.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.view.impl.TerminalEditorFactory
import com.intellij.terminal.frontend.view.impl.TerminalMouseEventsHandler
import com.intellij.terminal.frontend.view.impl.setupMouseEventsHandling
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.util.terminalProjectScope
import org.junit.jupiter.api.Test
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import kotlin.math.ceil

/**
 * Checks that a grid-based coordinate system is used for mouse event submitted to [TerminalMouseEventsHandler]
 * from [setupMouseEventsHandling]
 */
@TestApplication
internal class TerminalMouseEventsGridTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  @Test
  fun `setupMouseEventsHandling forwards mouse press and release with grid coordinates`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val events = mutableListOf<MouseGridEvent>()
      val editor = createEditorWithMouseEventsHandling(text = "abc", events = events)

      val mouseListener = editor.mouseListener
      val cell0Point = editor.pointInGrid(cellX = 0.5)
      val cell1Point = editor.pointInGrid(cellX = 1.5)
      mouseListener.mousePressed(editor.mouseEvent(MouseEvent.MOUSE_PRESSED, cell0Point, clickCount = 1, button = MouseEvent.BUTTON1))
      mouseListener.mouseReleased(editor.mouseEvent(MouseEvent.MOUSE_RELEASED, cell0Point, clickCount = 1, button = MouseEvent.BUTTON1))
      mouseListener.mousePressed(editor.mouseEvent(MouseEvent.MOUSE_PRESSED, cell1Point, clickCount = 1, button = MouseEvent.BUTTON1))
      mouseListener.mouseReleased(editor.mouseEvent(MouseEvent.MOUSE_RELEASED, cell1Point, clickCount = 1, button = MouseEvent.BUTTON1))

      assertThat(events).containsExactly(
        MouseGridEvent.Pressed(0, 0),
        MouseGridEvent.Released(0, 0),
        MouseGridEvent.Pressed(1, 0),
        MouseGridEvent.Released(1, 0),
      )
    }

  @Test
  fun `setupMouseEventsHandling forwards mouse wheel with grid coordinates`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val events = mutableListOf<MouseGridEvent>()
    val editor = createEditorWithMouseEventsHandling(text = "abc", events = events)

    val point = editor.pointInGrid(cellX = 2.5)
    val wheelEvent = MouseWheelEvent(
      editor.scrollPane,
      MouseEvent.MOUSE_WHEEL,
      System.currentTimeMillis(),
      0,
      point.x,
      point.y,
      0,
      false,
      MouseWheelEvent.WHEEL_UNIT_SCROLL,
      1,
      1,
    )
    editor.scrollPane.mouseWheelListeners.forEach { it.mouseWheelMoved(wheelEvent) }

    assertThat(events).containsExactly(
      MouseGridEvent.WheelMoved(2, 0),
    )
  }

  @Test
  fun `setupMouseEventsHandling forwards mouse move with grid coordinates`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val events = mutableListOf<MouseGridEvent>()
    val editor = createEditorWithMouseEventsHandling(text = "abc", events = events)

    val mouseEvent = editor.mouseEvent(MouseEvent.MOUSE_MOVED, editor.pointInGrid(cellX = 1.5))
    editor.contentComponent.mouseMotionListeners.forEach { it.mouseMoved(mouseEvent) }

    assertThat(events).containsExactly(
      MouseGridEvent.Moved(1, 0),
    )
  }

  @Test
  fun `setupMouseEventsHandling forwards mouse drag with grid coordinates`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val events = mutableListOf<MouseGridEvent>()
    val editor = createEditorWithMouseEventsHandling(text = "abc", events = events)

    val mouseEvent = editor.mouseEvent(
      MouseEvent.MOUSE_DRAGGED,
      editor.pointInGrid(cellX = 2.5),
      modifiers = InputEvent.BUTTON1_DOWN_MASK,
      button = MouseEvent.BUTTON1,
    )
    editor.contentComponent.mouseMotionListeners.forEach { it.mouseDragged(mouseEvent) }

    assertThat(events).containsExactly(
      MouseGridEvent.Dragged(2, 0),
    )
  }

  @Test
  fun `setupMouseEventsHandling forwards mouse move over double-width character with grid coordinates`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val events = mutableListOf<MouseGridEvent>()
      val editor = createEditorWithMouseEventsHandling(text = "a한b", events = events)

      val leftHalfPoint = editor.pointInGrid(cellX = 1.5)
      val rightHalfPoint = editor.pointInGrid(cellX = 2.5)

      editor.contentComponent.mouseMotionListeners.forEach {
        it.mouseMoved(editor.mouseEvent(MouseEvent.MOUSE_MOVED, leftHalfPoint))
      }
      editor.contentComponent.mouseMotionListeners.forEach {
        it.mouseMoved(editor.mouseEvent(MouseEvent.MOUSE_MOVED, rightHalfPoint))
      }

      assertThat(events).containsExactly(
        MouseGridEvent.Moved(1, 0),
        MouseGridEvent.Moved(2, 0),
      )
    }

  private class RecordingTerminalMouseEventsHandler(
    private val events: MutableList<MouseGridEvent>,
  ) : TerminalMouseEventsHandler {
    override fun onMouseEvent(x: Int, y: Int, event: MouseEvent) {
      when (event.id) {
        MouseEvent.MOUSE_PRESSED -> events += MouseGridEvent.Pressed(x, y)
        MouseEvent.MOUSE_RELEASED -> events += MouseGridEvent.Released(x, y)
        MouseEvent.MOUSE_MOVED -> events += MouseGridEvent.Moved(x, y)
        MouseEvent.MOUSE_DRAGGED -> events += MouseGridEvent.Dragged(x, y)
        MouseEvent.MOUSE_WHEEL -> events += MouseGridEvent.WheelMoved(x, y)
      }
    }
  }

  private sealed class MouseGridEvent {
    data class Pressed(val x: Int, val y: Int) : MouseGridEvent()
    data class Released(val x: Int, val y: Int) : MouseGridEvent()
    data class Moved(val x: Int, val y: Int) : MouseGridEvent()
    data class Dragged(val x: Int, val y: Int) : MouseGridEvent()
    data class WheelMoved(val x: Int, val y: Int) : MouseGridEvent()
  }

  /**
   * Creates an editor of 20 columns, sets up [setupMouseEventsHandling] with a handler that records into [events],
   * and then sets [text].
   */
  private fun createEditorWithMouseEventsHandling(text: String, events: MutableList<MouseGridEvent>): EditorImpl {
    val editor = createEditor(columns = 20)
    setupMouseEventsHandling(
      editor = editor,
      eventsHandler = RecordingTerminalMouseEventsHandler(events),
      disposable = testRootDisposable,
    )
    editor.document.setText(text)
    return editor as EditorImpl
  }

  private fun createEditor(columns: Int): EditorEx {
    val scope = terminalProjectScope(project).childScope("TerminalOutputEditor")
    Disposer.register(testRootDisposable) { scope.cancel() }
    val editor = TerminalEditorFactory.createOutputEditor(project, JBTerminalSystemSettingsProvider(), scope)
    val characterGrid = editor.characterGrid ?: error("Character grid is not initialized")
    val widthInPixels = ceil(columns * characterGrid.charWidth).toInt()
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, widthInPixels, 3 * editor.lineHeight)
    assertThat(characterGrid.columns).isEqualTo(columns)
    return editor
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}

/** A point in the middle of the first line, at [cellX] cells from the left edge. */
private fun EditorImpl.pointInGrid(cellX: Double): Point {
  val characterGrid = characterGrid ?: error("Character grid is not initialized")
  return Point((characterGrid.charWidth * cellX).toInt(), lineHeight / 2)
}

/** A mouse event on the content component of the editor at [point]. */
private fun EditorImpl.mouseEvent(
  id: Int,
  point: Point,
  modifiers: Int = 0,
  clickCount: Int = 0,
  button: Int = MouseEvent.NOBUTTON,
): MouseEvent {
  return MouseEvent(contentComponent, id, System.currentTimeMillis(), modifiers, point.x, point.y, clickCount, false, button)
}
