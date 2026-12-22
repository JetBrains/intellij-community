package com.intellij.driver.sdk.ui

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.impl.RefWrapper
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.model.RemoteMouseButton
import com.intellij.driver.sdk.ui.remote.Component
import com.intellij.driver.sdk.ui.remote.INPUT_EVENTS_ROBOT_FQN
import com.intellij.driver.sdk.ui.remote.Robot
import com.intellij.driver.sdk.ui.remote.Window
import com.intellij.driver.sdk.waitFor
import com.intellij.openapi.diagnostic.logger
import java.awt.Point

/**
 * Reports whether the focus owner is in [window] or in a window that [window] owns, as a popup or a dialog.
 * The AWT parent of a window is its owner.
 */
internal fun Driver.isFocusOwnerIn(window: Component): Boolean {
  val focusOwner = utility(KeyboardFocusManagerRef::class).getCurrentKeyboardFocusManager().getFocusOwner() ?: return false
  return utility(SwingUtilities::class).isDescendingFrom(focusOwner, window)
}

/**
 * Gives the focus to the window of [component] with a click at [point]. Choose [point] at a place where a click starts no action.
 *
 * The IDE brings the window to the front. `AppIcon.requestFocus` then asks the OS to take the focus from another application.
 * A robot with the native pointer then clicks [point] without a delivery check.
 * On X11, Windows and macOS only a native click gives the focus to a window.
 * The IDE can consume the press.
 * `InputEventsRobot`, as on Wayland, does not click: a posted click cannot give the focus to a window (AT-4884).
 * The call does not wait for the focus.
 */
internal fun Driver.clickForFocus(component: Component, point: Point, robot: Robot = ui.robot) {
  val window = utility(SwingUtilities::class).getRoot(component)?.let { cast(it, Window::class) }
  if (window != null) withContext(OnDispatcher.EDT) {
    window.toFront()
    utility(AppIconRef::class).getInstance().requestFocus(window)
  }
  if (!robot.hasNativePointer()) return
  robot.click(component.screenPoint(point), RemoteMouseButton.LEFT, 1)
}

/**
 * Moves the native pointer to [point] of [component] without a click.
 * Does nothing with `InputEventsRobot`, as on Wayland: it has no native pointer.
 */
internal fun movePointer(component: Component, point: Point, robot: Robot) {
  if (robot.hasNativePointer()) robot.moveMouse(component.screenPoint(point))
}

private fun Robot.hasNativePointer(): Boolean = (this as? RefWrapper)?.getRef()?.className() != INPUT_EVENTS_ROBOT_FQN

private fun Component.screenPoint(point: Point): Point = getLocationOnScreen().apply { translate(point.x, point.y) }

/**
 * Gives the focus to [window] with [click] if the focus owner is not in [window] or in a window that [window] owns,
 * or if the IDE does not have the input focus. Then waits until it has it. By default [click] clicks the title of [window].
 */
internal fun Driver.ensureWindowFocused(window: Component, robot: Robot, click: () -> Unit = { clickTitleForFocus(window, robot) }) {
  if (hasInputFocusIn(window, robot)) return
  click()
  waitFor("The window of the IDE has the input focus") { hasInputFocusIn(window, robot) }
}

/** Reports whether the focus owner is in [window] and the IDE has the input focus: the OS sends the keys to the IDE. */
private fun Driver.hasInputFocusIn(window: Component, robot: Robot): Boolean = isFocusOwnerIn(window) && robot.hasInputFocusOrUnknown()

/** Reports whether a window of the IDE has the focus owner and the IDE has the input focus. */
internal fun Driver.ideHasInputFocus(robot: Robot): Boolean {
  val focusOwner = utility(KeyboardFocusManagerRef::class).getCurrentKeyboardFocusManager().getFocusOwner()
  return focusOwner != null && robot.hasInputFocusOrUnknown()
}

/** An IDE built before [Robot.hasInputFocus] fails the check, so it then gives true. */
private fun Robot.hasInputFocusOrUnknown(): Boolean {
  try {
    return hasInputFocus()
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    logger<Driver>().info("The input focus check is not available: ${e.message}")
    return true
  }
}

/** Gives the focus to [window] with [clickForFocus] at [titlePoint]. */
internal fun Driver.clickTitleForFocus(window: Component, robot: Robot) {
  clickForFocus(window, titlePoint(window), robot)
}

/**
 * The middle of the native title of [window], where a click starts no action.
 * Without a native title, it is the middle of the top edge. A component of the IDE can be there, see [hasNativeTitle].
 */
internal fun Driver.titlePoint(window: Component): Point = Point(window.width / 2, titleHeight(window) / 2)

/** Reports whether the OS draws the title of [window]. The IDE can draw its main toolbar in the place of the title. */
internal fun Driver.hasNativeTitle(window: Component): Boolean = titleHeight(window) > 0

/** Reports whether [window] has no owner or has a native title. A popup has an owner and no native title. */
internal fun Driver.isOwnerlessOrTitled(window: Window): Boolean = window.getOwner() == null || hasNativeTitle(window)

/** The height of the native title of [window], or 0 when the window has no such title. */
private fun Driver.titleHeight(window: Component): Int {
  val rootPane = utility(SwingUtilities::class).getRootPane(window) ?: return 0
  return rootPane.getLocationOnScreen().y - window.getLocationOnScreen().y
}

@Remote("com.intellij.ui.AppIcon")
private interface AppIconRef {
  fun getInstance(): AppIconRef
  fun requestFocus(window: Window)
}

@Remote("java.awt.KeyboardFocusManager")
internal interface KeyboardFocusManagerRef {
  fun getCurrentKeyboardFocusManager(): KeyboardFocusManagerRef
  fun getFocusOwner(): Component?
}
