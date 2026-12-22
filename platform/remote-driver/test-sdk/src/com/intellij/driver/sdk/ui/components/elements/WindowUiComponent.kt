package com.intellij.driver.sdk.ui.components.elements

import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.clickTitleForFocus
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.ensureWindowFocused
import com.intellij.driver.sdk.ui.isFocusOwnerIn
import com.intellij.driver.sdk.ui.remote.Window
import java.awt.Rectangle

open class WindowUiComponent(data: ComponentData) : UiComponent(data) {
  private val windowComponent get() = driver.cast(component, Window::class)

  /**
   * Reports whether the focus owner is in this window or in a window that it owns, as a popup or a dialog.
   * The call does not press a key, so a wait can call it often. It does not prove that the IDE has the input focus, see [ensureFocused].
   */
  fun hasFocusOwner(): Boolean = driver.isFocusOwnerIn(component)

  fun dispose() = callOnEdt { windowComponent.dispose() }

  /** Brings the window to the front, as `java.awt.Window.toFront` does. The window can stay without the focus, see [ensureFocused]. */
  open fun toFront() = callOnEdt { windowComponent.toFront() }

  /**
   * Gives the focus to this window if the focus owner is not in it or in a window that it owns, as a popup or a dialog,
   * or if the IDE does not have the input focus. Then waits until it has it.
   *
   * The Driver gives the focus to the IDE after the start and after a reused IDE reopens the project, see
   * [com.intellij.driver.sdk.ui.components.common.ensureIdeFocused]. Do not call it at the start of a test.
   * Call it when the test switches between windows of the IDE, or when a window did not take the focus.
   */
  fun ensureFocused() {
    driver.ensureWindowFocused(component, robot, ::clickForFocus)
  }

  /**
   * Clicks the window for the focus in the middle of its native title, where the click starts no action.
   * Without a native title, it clicks the middle of the top edge. A component of the IDE can be there.
   */
  protected open fun clickForFocus() {
    driver.clickTitleForFocus(component, robot)
  }

  fun setBounds(x: Int, y: Int, width: Int, height: Int) = callOnEdt { windowComponent.setBounds(x, y, width, height) }

  fun setBounds(bounds: Rectangle) = setBounds(bounds.x, bounds.y, bounds.width, bounds.height)

  private fun <T> callOnEdt(block: () -> T) = driver.withContext(OnDispatcher.EDT) { block() }
}