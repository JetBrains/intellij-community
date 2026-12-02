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
      val editor = createEditor(columns = 20)
      val events = mutableListOf<MouseGridEvent>()
      setupMouseEventsHandling(
        editor = editor,
        eventsHandler = RecordingTerminalMouseEventsHandler(events),
        disposable = testRootDisposable,
      )
      editor.document.setText("abc")

      val characterGrid = (editor as EditorImpl).characterGrid ?: error("Character grid is not initialized")
      val mouseListener = editor.mouseListener
      val cell0Point = Point((characterGrid.charWidth * 0.5).toInt(), editor.lineHeight / 2)
      val cell1Point = Point((characterGrid.charWidth * 1.5).toInt(), editor.lineHeight / 2)
      mouseListener.mousePressed(MouseEvent(editor.contentComponent,
                                            MouseEvent.MOUSE_PRESSED,
                                            System.currentTimeMillis(),
                                            0,
                                            cell0Point.x,
                                            cell0Point.y,
                                            1,
                                            false,
                                            MouseEvent.BUTTON1))
      mouseListener.mouseReleased(MouseEvent(editor.contentComponent,
                                             MouseEvent.MOUSE_RELEASED,
                                             System.currentTimeMillis(),
                                             0,
                                             cell0Point.x,
                                             cell0Point.y,
                                             1,
                                             false,
                                             MouseEvent.BUTTON1))
      mouseListener.mousePressed(MouseEvent(editor.contentComponent,
                                            MouseEvent.MOUSE_PRESSED,
                                            System.currentTimeMillis(),
                                            0,
                                            cell1Point.x,
                                            cell1Point.y,
                                            1,
                                            false,
                                            MouseEvent.BUTTON1))
      mouseListener.mouseReleased(MouseEvent(editor.contentComponent,
                                             MouseEvent.MOUSE_RELEASED,
                                             System.currentTimeMillis(),
                                             0,
                                             cell1Point.x,
                                             cell1Point.y,
                                             1,
                                             false,
                                             MouseEvent.BUTTON1))

      assertThat(events).containsExactly(
        MouseGridEvent.Pressed(0, 0),
        MouseGridEvent.Released(0, 0),
        MouseGridEvent.Pressed(1, 0),
        MouseGridEvent.Released(1, 0),
      )
    }

  @Test
  fun `setupMouseEventsHandling forwards mouse wheel with grid coordinates`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createEditor(columns = 20)
    val events = mutableListOf<MouseGridEvent>()
    setupMouseEventsHandling(
      editor = editor,
      eventsHandler = RecordingTerminalMouseEventsHandler(events),
      disposable = testRootDisposable,
    )
    editor.document.setText("abc")

    val characterGrid = (editor as EditorImpl).characterGrid ?: error("Character grid is not initialized")
    val point = Point((characterGrid.charWidth * 2.5).toInt(), editor.lineHeight / 2)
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
    val editor = createEditor(columns = 20)
    val events = mutableListOf<MouseGridEvent>()
    setupMouseEventsHandling(
      editor = editor,
      eventsHandler = RecordingTerminalMouseEventsHandler(events),
      disposable = testRootDisposable,
    )
    editor.document.setText("abc")

    val characterGrid = (editor as EditorImpl).characterGrid ?: error("Character grid is not initialized")
    val point = Point((characterGrid.charWidth * 1.5).toInt(), editor.lineHeight / 2)
    val mouseEvent = MouseEvent(
      editor.contentComponent,
      MouseEvent.MOUSE_MOVED,
      System.currentTimeMillis(),
      0,
      point.x,
      point.y,
      0,
      false,
      MouseEvent.NOBUTTON,
    )
    editor.contentComponent.mouseMotionListeners.forEach { it.mouseMoved(mouseEvent) }

    assertThat(events).containsExactly(
      MouseGridEvent.Moved(1, 0),
    )
  }

  @Test
  fun `setupMouseEventsHandling forwards mouse drag with grid coordinates`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createEditor(columns = 20)
    val events = mutableListOf<MouseGridEvent>()
    setupMouseEventsHandling(
      editor = editor,
      eventsHandler = RecordingTerminalMouseEventsHandler(events),
      disposable = testRootDisposable,
    )
    editor.document.setText("abc")

    val characterGrid = (editor as EditorImpl).characterGrid ?: error("Character grid is not initialized")
    val point = Point((characterGrid.charWidth * 2.5).toInt(), editor.lineHeight / 2)
    val mouseEvent = MouseEvent(
      editor.contentComponent,
      MouseEvent.MOUSE_DRAGGED,
      System.currentTimeMillis(),
      InputEvent.BUTTON1_DOWN_MASK,
      point.x,
      point.y,
      0,
      false,
      MouseEvent.BUTTON1,
    )
    editor.contentComponent.mouseMotionListeners.forEach { it.mouseDragged(mouseEvent) }

    assertThat(events).containsExactly(
      MouseGridEvent.Dragged(2, 0),
    )
  }

  @Test
  fun `setupMouseEventsHandling forwards mouse move over double-width character with grid coordinates`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val editor = createEditor(columns = 20)
      val events = mutableListOf<MouseGridEvent>()
      setupMouseEventsHandling(
        editor = editor,
        eventsHandler = RecordingTerminalMouseEventsHandler(events),
        disposable = testRootDisposable,
      )
      editor.document.setText("a한b")

      val characterGrid = (editor as EditorImpl).characterGrid ?: error("Character grid is not initialized")
      val leftHalfPoint = Point((characterGrid.charWidth * 1.5).toInt(), editor.lineHeight / 2)
      val rightHalfPoint = Point((characterGrid.charWidth * 2.5).toInt(), editor.lineHeight / 2)

      editor.contentComponent.mouseMotionListeners.forEach {
        it.mouseMoved(
          MouseEvent(
            editor.contentComponent,
            MouseEvent.MOUSE_MOVED,
            System.currentTimeMillis(),
            0,
            leftHalfPoint.x,
            leftHalfPoint.y,
            0,
            false,
            MouseEvent.NOBUTTON,
          )
        )
      }
      editor.contentComponent.mouseMotionListeners.forEach {
        it.mouseMoved(
          MouseEvent(
            editor.contentComponent,
            MouseEvent.MOUSE_MOVED,
            System.currentTimeMillis(),
            0,
            rightHalfPoint.x,
            rightHalfPoint.y,
            0,
            false,
            MouseEvent.NOBUTTON,
          )
        )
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
