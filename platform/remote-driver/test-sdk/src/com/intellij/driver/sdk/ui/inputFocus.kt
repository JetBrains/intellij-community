package com.intellij.driver.sdk.ui

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.ui.remote.Component
import com.intellij.driver.sdk.ui.remote.Window

/**
 * Reports whether a window of the IDE has the focus.
 * AWT gives no focused window when another application has the focus.
 */
internal fun Driver.isIdeFocused(): Boolean =
  utility(KeyboardFocusManagerRef::class).getCurrentKeyboardFocusManager().getFocusedWindow() != null

/**
 * Reports whether the focus owner is in [window] or in a window that [window] owns, as a popup or a dialog.
 * The AWT parent of a window is its owner.
 */
internal fun Driver.isFocusOwnerIn(window: Component): Boolean {
  val focusOwner = utility(KeyboardFocusManagerRef::class).getCurrentKeyboardFocusManager().getFocusOwner() ?: return false
  return utility(SwingUtilities::class).isDescendingFrom(focusOwner, window)
}

@Remote("java.awt.KeyboardFocusManager")
internal interface KeyboardFocusManagerRef {
  fun getCurrentKeyboardFocusManager(): KeyboardFocusManagerRef
  fun getFocusedWindow(): Window?
  fun getFocusOwner(): Component?
}
