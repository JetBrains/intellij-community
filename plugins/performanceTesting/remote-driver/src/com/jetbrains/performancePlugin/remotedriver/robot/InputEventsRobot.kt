// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.remotedriver.robot

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import com.jetbrains.performancePlugin.remotedriver.waitFor
import org.assertj.swing.awt.AWT.visibleCenterOf
import org.assertj.swing.core.MouseButton
import org.assertj.swing.core.Robot
import org.assertj.swing.timing.Pause.pause
import java.awt.Color
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.util.concurrent.ConcurrentHashMap
import javax.swing.SwingUtilities
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

internal class InputEventsRobot(
  basicRobot: Robot,
  awtRobot: java.awt.Robot,
) : AbstractIdeRobot(basicRobot, awtRobot) {

  private val pressedModifiers = ConcurrentHashMap.newKeySet<Int>()

  /** The time and the screen point of the last press of a click gesture, see [awaitNoMultiClickWith]. */
  @Volatile
  private var lastPress: Pair<Long, Point>? = null

  init {
    settings().apply {
      // Slows down input events so the UI can keep up (reduces test flakiness). A harness that waits for the UI itself
      // sets a shorter pause with the system property.
      delayBetweenEvents(Integer.getInteger(DELAY_BETWEEN_EVENTS_PROPERTY, DEFAULT_DELAY_BETWEEN_EVENTS_MS))
      simpleWaitForIdle(true)
      timeoutToFindPopup(1000)
    }
  }

  override fun getColor(component: Component, point: Point?): Color {
    if (!StartupUiUtil.isWaylandToolkit()) {
      return super.getColor(component, point)
    }

    val where = point ?: Point(component.width / 2, component.height / 2)
    val image = ImageUtil.createImage(component.width, component.height, BufferedImage.TYPE_INT_ARGB)
    performOnEdt { component.paintAll(image.createGraphics()) }
    @Suppress("UseJBColor")
    return Color(image.getRGB(where.x, where.y), true)
  }

  override fun moveMouse(component: Component) {
    moveMouseTo(component, where = null)
  }

  override fun moveMouse(component: Component, point: Point) {
    moveMouseTo(component, where = point)
  }

  private fun moveMouseTo(component: Component, where: Point?) {
    val (window, relPoint) = locateInWindow(component, where, ::windowOf)
    val keyboardModifiers = currentModifiers()

    // two mouse move events to make selection works with list popups (see com.intellij.ui.popup.list.ListPopupImpl.MyMouseMotionListener#mouseMoved(java.awt.event.MouseEvent))
    postInputEvent(MouseEvent(window, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), keyboardModifiers,
                              relPoint.x + 1, relPoint.y, 0, false, MouseEvent.NOBUTTON))
    postInputEvent(MouseEvent(window, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), keyboardModifiers,
                              relPoint.x, relPoint.y, 0, false, MouseEvent.NOBUTTON))
  }

  override fun moveMouse(c: Component, x: Int, y: Int) {
    moveMouse(c, Point(x, y))
  }

  override fun moveMouse(point: Point) {
    moveMouse(point.x, point.y)
  }

  override fun moveMouse(x: Int, y: Int) {
    val screenPoint = Point(x, y)
    val window = performOnEdt {
      Window.getWindows().lastOrNull { w -> w.isShowing && w.bounds.contains(screenPoint) }
    } ?: error("No window found for point $screenPoint")

    postInputEvent(MouseEvent(window, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), currentModifiers(), x - window.x, y - window.y, 0, false, MouseEvent.NOBUTTON))
  }

  override fun click(where: Point, mouseButton: MouseButton, times: Int) {
    throw UnsupportedOperationException("clicking on arbitrary point is not supported, see AT-4884")
  }

  override fun pressKey(keyCode: Int) {
    pressedModifiers.add(keyCode)
    postInputEvent(KeyEvent(waitForFocusOwner(), KeyEvent.KEY_PRESSED, System.currentTimeMillis(), currentModifiers(), keyCode, KeyEvent.CHAR_UNDEFINED))
  }

  override fun releaseKey(keyCode: Int) {
    pressedModifiers.remove(keyCode)
    postInputEvent(KeyEvent(waitForFocusOwner(), KeyEvent.KEY_RELEASED, System.currentTimeMillis(), currentModifiers(), keyCode, KeyEvent.CHAR_UNDEFINED))
  }

  override fun doublePressKeyAndHold(key: Int) {
    pressKey(key)
    releaseKey(key)
    pressKey(key)
  }

  /**
   * Types one character as a keyboard does: pressed, typed, released.
   *
   * A `KEY_TYPED` on its own is not a keystroke, and a component is entitled to say so. The reworked
   * terminal ignores a `KEY_TYPED` whose `KEY_PRESSED` it never saw (`TerminalEventDispatcher`), so a
   * typed-only stream reached it as silence — the panel was focused, every character was posted, and
   * nothing was ever echoed. Components that only read `KEY_TYPED`, such as Swing text fields, are
   * unaffected: a plain letter's `KEY_PRESSED` inserts nothing on its own.
   *
   * The focus owner is resolved once and reused for all three events, so a focus change mid-character
   * cannot deliver half a keystroke to one component and half to another.
   */
  override fun type(character: Char) {
    val focusOwner = waitForFocusOwner()
    val keyCode = KeyEvent.getExtendedKeyCodeForChar(character.code)
    if (keyCode == KeyEvent.VK_UNDEFINED) {
      // No key produces this character on its own (composed input, most symbols outside the keyboard layout).
      // The typed event is all a real keyboard would deliver here too.
      postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_TYPED, System.currentTimeMillis(), currentModifiers(), KeyEvent.VK_UNDEFINED, character))
      return
    }
    val modifiers = currentModifiers() or if (character.isUpperCase()) InputEvent.SHIFT_DOWN_MASK else 0
    postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), modifiers, keyCode, KeyEvent.CHAR_UNDEFINED))
    postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_TYPED, System.currentTimeMillis(), modifiers, KeyEvent.VK_UNDEFINED, character))
    postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), modifiers, keyCode, KeyEvent.CHAR_UNDEFINED))
  }

  override fun enterText(text: String) {
    text.forEach { type(it) }
  }

  override fun strictClick(component: Component, point: Point?) {
    click(component, point ?: visibleCenterOf(component), MouseButton.LEFT_BUTTON, 1)
  }

  override fun dragAndDrop(fromComponent: Component, fromPoint: Point, toComponent: Component, toPoint: Point) {
    val (from, to) = performOnEdt {
      locateInWindow(fromComponent, fromPoint, ::windowOf) to locateInWindow(toComponent, toPoint, ::windowOf)
    }!!
    val (fromWindow, fromRel) = from
    val (toWindow, toRel) = to

    val fromScreenPos = performOnEdt { fromWindow.locationOnScreen }!!
    val toScreenPos = if (toWindow === fromWindow) fromScreenPos else performOnEdt { toWindow.locationOnScreen }!!

    @Suppress("DEPRECATION")
    val pressModifiers = currentModifiers() or InputEvent.BUTTON1_DOWN_MASK
    @Suppress("DEPRECATION")
    val releaseModifiers = currentModifiers()

    postInputEvent(MouseEvent(fromWindow, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), currentModifiers(), fromRel.x, fromRel.y, fromScreenPos.x + fromRel.x, fromScreenPos.y + fromRel.y, 0, false, MouseEvent.NOBUTTON))
    postInputEvent(MouseEvent(fromWindow, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), pressModifiers, fromRel.x, fromRel.y, fromScreenPos.x + fromRel.x, fromScreenPos.y + fromRel.y, 1, false, MouseEvent.BUTTON1))
    pauseBetweenEvents()
    // Two drag events are required: the first exits the dead zone and sets dragSource (isDragOut
    // checks dragSource == null and returns false); the second triggers isDragOut with dragSource set.
    postInputEvent(MouseEvent(toWindow, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(), pressModifiers, toRel.x, toRel.y, toScreenPos.x + toRel.x, toScreenPos.y + toRel.y, 1, false, MouseEvent.NOBUTTON))
    pauseBetweenEvents()
    postInputEvent(MouseEvent(toWindow, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(), pressModifiers, toRel.x, toRel.y, toScreenPos.x + toRel.x, toScreenPos.y + toRel.y, 1, false, MouseEvent.NOBUTTON))
    pauseBetweenEvents()
    postInputEvent(MouseEvent(toWindow, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), releaseModifiers, toRel.x, toRel.y, toScreenPos.x + toRel.x, toScreenPos.y + toRel.y, 1, false, MouseEvent.BUTTON1))
  }

  override fun doClick(component: Component, where: Point?, mouseButton: MouseButton, clickCount: Int) {
    postClickEvent(component, mouseButton, clickCount, where)
  }

  override fun doPressAndReleaseKey(keyCode: Int, modifiers: Int) {
    postKeyEvents(keyCode, toExtendedModifiers(modifiers))
  }

  private fun postClickEvent(component: Component, button: MouseButton = MouseButton.LEFT_BUTTON, clickCount: Int = 1, where: Point? = null) {
    val awtBtn = button.awtButton
    val buttonDownMask = button.awtButtonDownMask
    @Suppress("DEPRECATION")
    val buttonLegacyMask = when (button) {
      MouseButton.LEFT_BUTTON -> InputEvent.BUTTON1_MASK
      MouseButton.RIGHT_BUTTON -> InputEvent.BUTTON3_MASK
      MouseButton.MIDDLE_BUTTON -> InputEvent.BUTTON2_MASK
    }
    val (window, clickPoint) = locateInWindow(component, where, ::windowOf)
    val keyboardModifiers = currentModifiers()

    moveMouse(window, clickPoint)
    awaitNoMultiClickWith(window, clickPoint)

    // The clicks of one multi-click go out back to back, and the inter-event slowdown applies once, after
    // the whole gesture. Pausing between them makes a double-click stop being one: `ClickListener` derives
    // the count from the *timestamps* of consecutive presses rather than from `MouseEvent.getClickCount()`,
    // and resets it to 1 as soon as they are further apart than `UIUtil.getMultiClickInterval()` — 500 ms by
    // default, and whatever the desktop says otherwise. At the 400 ms this robot sets to let the UI keep up,
    // a double-click arrived as two single clicks: the tree row selected, and
    // `EditSourceOnDoubleClickHandler` never fired. `java.awt.Robot` never showed this because it delivers
    // the two clicks milliseconds apart.
    //
    // Each event of the gesture has the time of its first press. `postInputEvent` waits until the UI thread ran the
    // event, so on a busy UI thread the real times of two presses can be further apart than that interval.
    val gestureTime = System.currentTimeMillis()
    for (i in 1..clickCount) {
      postInputEvent(MouseEvent(window, MouseEvent.MOUSE_PRESSED, gestureTime, keyboardModifiers or buttonDownMask or buttonLegacyMask,
                                clickPoint.x, clickPoint.y, i, awtBtn == MouseEvent.BUTTON3, awtBtn))
      postInputEvent(MouseEvent(window, MouseEvent.MOUSE_RELEASED, gestureTime, keyboardModifiers or buttonLegacyMask,
                                clickPoint.x, clickPoint.y, i, false, awtBtn))
      postInputEvent(MouseEvent(window, MouseEvent.MOUSE_CLICKED, gestureTime, keyboardModifiers or buttonLegacyMask,
                                clickPoint.x, clickPoint.y, i, false, awtBtn))
    }
    pauseBetweenEvents()
  }

  private fun postKeyEvents(keyCode: Int, modifiers: Int = 0) {
    val focusOwner = waitForFocusOwner()
    val fullModifiers = modifiers or currentModifiers()
    val allModifierKeys = modifierKeyCodes(fullModifiers)
    val modifiersToPressKeys = allModifierKeys.filter { it !in pressedModifiers }

    modifiersToPressKeys.forEach { modKey ->
      postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, modKey, KeyEvent.CHAR_UNDEFINED))
    }
    if (keyCode !in allModifierKeys) {
      postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), fullModifiers, keyCode, KeyEvent.CHAR_UNDEFINED))
      pauseBetweenEvents()
      val keyChar = keyCharForTyped(keyCode, fullModifiers and InputEvent.SHIFT_DOWN_MASK != 0)
      if (keyChar != null) {
        postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_TYPED, System.currentTimeMillis(), fullModifiers, KeyEvent.VK_UNDEFINED, keyChar))
      }
      postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), fullModifiers, keyCode, KeyEvent.CHAR_UNDEFINED))
    }
    modifiersToPressKeys.reversed().forEach { modKey ->
      postInputEvent(KeyEvent(focusOwner, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), 0, modKey, KeyEvent.CHAR_UNDEFINED))
    }
  }

  private fun keyCharForTyped(keyCode: Int, shift: Boolean): Char? = when (keyCode) {
    in KeyEvent.VK_A..KeyEvent.VK_Z -> ('a' + (keyCode - KeyEvent.VK_A)).let { if (shift) it.uppercaseChar() else it }
    in KeyEvent.VK_0..KeyEvent.VK_9 -> '0' + (keyCode - KeyEvent.VK_0)
    else -> null
  }

  private fun pauseBetweenEvents() {
    pause(settings().delayBetweenEvents().toLong())
  }

  /**
   * Waits until a press at [point] of [window] can no longer join the last click gesture into one multi-click.
   *
   * `ClickListener` counts presses at one point as a multi-click while they are less than
   * `UIUtil.getMultiClickInterval()` apart. Two single clicks on one row then act as a double-click (AT-4667). A pause
   * between events of the multi-click interval or longer covers this case, and a shorter pause needs this wait.
   */
  private fun awaitNoMultiClickWith(window: Window, point: Point) {
    val screenPoint = Point(point).also { SwingUtilities.convertPointToScreen(it, window) }
    lastPress?.let { (pressedAt, pressedPoint) ->
      val distance = maxOf(Math.abs(pressedPoint.x - screenPoint.x), Math.abs(pressedPoint.y - screenPoint.y))
      val wait = UIUtil.getMultiClickInterval() + 1 - (System.currentTimeMillis() - pressedAt)
      if (distance <= MULTI_CLICK_DISTANCE && wait > 0) pause(wait)
    }
    lastPress = System.currentTimeMillis() to screenPoint
  }

  private fun waitForFocusOwner(): Component {
    var focusOwner: Component? = null
    waitFor(3.seconds.toJavaDuration(), 200.milliseconds.toJavaDuration(), "No focus owner found") {
      focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
      focusOwner != null
    }
    return focusOwner!!
  }

  private fun postInputEvent(inputEvent: InputEvent) {
    IdeEventQueue.getInstance().postEvent(inputEvent)
    ApplicationManager.getApplication().invokeAndWait({}, ModalityState.any())
  }

  private fun currentModifiers(): Int {
    var mask = 0
    for (keyCode in pressedModifiers) {
      mask = mask or when (keyCode) {
        KeyEvent.VK_SHIFT -> InputEvent.SHIFT_DOWN_MASK
        KeyEvent.VK_CONTROL -> InputEvent.CTRL_DOWN_MASK
        KeyEvent.VK_ALT -> InputEvent.ALT_DOWN_MASK
        KeyEvent.VK_META -> InputEvent.META_DOWN_MASK
        KeyEvent.VK_ALT_GRAPH -> InputEvent.ALT_GRAPH_DOWN_MASK
        else -> 0
      }
    }
    return mask
  }

  private fun modifierKeyCodes(extendedModifiers: Int): Set<Int> = buildSet {
    if (extendedModifiers and InputEvent.SHIFT_DOWN_MASK != 0) add(KeyEvent.VK_SHIFT)
    if (extendedModifiers and InputEvent.CTRL_DOWN_MASK != 0) add(KeyEvent.VK_CONTROL)
    if (extendedModifiers and InputEvent.ALT_DOWN_MASK != 0) add(KeyEvent.VK_ALT)
    if (extendedModifiers and InputEvent.META_DOWN_MASK != 0) add(KeyEvent.VK_META)
    if (extendedModifiers and InputEvent.ALT_GRAPH_DOWN_MASK != 0) add(KeyEvent.VK_ALT_GRAPH)
  }

  @Suppress("DEPRECATION")
  private fun toExtendedModifiers(modifiers: Int): Int {
    var result = modifiers and (InputEvent.SHIFT_DOWN_MASK or InputEvent.CTRL_DOWN_MASK or
                                InputEvent.ALT_DOWN_MASK or InputEvent.META_DOWN_MASK or InputEvent.ALT_GRAPH_DOWN_MASK)
    if (modifiers and InputEvent.SHIFT_MASK != 0) result = result or InputEvent.SHIFT_DOWN_MASK
    if (modifiers and InputEvent.CTRL_MASK != 0) result = result or InputEvent.CTRL_DOWN_MASK
    if (modifiers and InputEvent.ALT_MASK != 0) result = result or InputEvent.ALT_DOWN_MASK
    if (modifiers and InputEvent.META_MASK != 0) result = result or InputEvent.META_DOWN_MASK
    if (modifiers and InputEvent.ALT_GRAPH_MASK != 0) result = result or InputEvent.ALT_GRAPH_DOWN_MASK
    return result
  }
}

private fun windowOf(component: Component): Window? = component as? Window ?: SwingUtilities.getWindowAncestor(component)

/**
 * The window of [component] and the point [where] of the component in the coordinates of that window.
 * A `null` [where] means the visible center.
 *
 * One EDT call reads the window and the point, so the component cannot leave the window between the two reads.
 * A point of a removed component has the coordinates of its removed parent, and a click there hits another place.
 *
 * @throws IllegalStateException if [windowOf] finds no window
 */
internal fun <W : Component> locateInWindow(component: Component, where: Point?, windowOf: (Component) -> W?): Pair<W, Point> =
  performOnEdt {
    val window = checkNotNull(windowOf(component)) { "$component is detached from the window" }
    val point = where ?: visibleCenterOf(component)
    window to if (component === window) point else SwingUtilities.convertPoint(component, point, window)
  }!!

/** The system property that sets the pause between input events in milliseconds. */
private const val DELAY_BETWEEN_EVENTS_PROPERTY = "driver.robot.input.events.delay.ms"

private const val DEFAULT_DELAY_BETWEEN_EVENTS_MS = 500

/** Twice the distance within which `ClickListener` counts two presses as one place, so a rounding never matters. */
private const val MULTI_CLICK_DISTANCE = 8
