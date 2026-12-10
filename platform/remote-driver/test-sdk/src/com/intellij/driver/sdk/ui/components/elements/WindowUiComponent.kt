package com.intellij.driver.sdk.ui.components.elements

import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.clickTitleForFocus
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.ensureWindowFocused
import com.intellij.driver.sdk.ui.remote.Window
import java.awt.Rectangle

open class WindowUiComponent(data: ComponentData) : UiComponent(data) {
  private val windowComponent get() = driver.cast(component, Window::class)

  /**
   * Reports whether AWT gives the focus to this window itself. A focused dialog or popup of the window gives false,
   * and a true result does not prove that the IDE has the input focus. To give the focus, call [ensureFocused].
   */
  fun isFocused(): Boolean = callOnEdt { windowComponent.isFocused() }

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

  /** Clicks the window for the focus at a place where the click starts no action: the middle of the native title, or of the top edge. */
  protected open fun clickForFocus() {
    driver.clickTitleForFocus(component, robot)
  }

  fun setBounds(x: Int, y: Int, width: Int, height: Int) = callOnEdt { windowComponent.setBounds(x, y, width, height) }

  fun setBounds(bounds: Rectangle) = setBounds(bounds.x, bounds.y, bounds.width, bounds.height)

  private fun <T> callOnEdt(block: () -> T) = driver.withContext(OnDispatcher.EDT) { block() }
}