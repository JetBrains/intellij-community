// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.menu

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.ex.WindowManagerListener
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.mac.screenmenu.Menu
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.system.OS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import javax.swing.JFrame

/**
 * The frameless main menu of macOS: the main menu that the system menu bar shows while the application has no project frame.
 *
 * The menu holds the File group and the Help group, see [createNoProjectFrameMenuActionGroup].
 * An owner frame that never becomes visible owns the menu, because each menu item needs a frame.
 *
 * The menu hides itself when a project frame appears, because that frame fills the system menu at its activation.
 * The listener for that event lives only while the menu shows: the scope of the menu owns the connection.
 *
 * Thread rules: [isSupported], [show] and [hide] are safe on any thread.
 * [show] and [hide] go to the EDT with [ModalityState.any], so they also run under a modal dialog.
 * Only the EDT reads and writes the state, and each of the two functions changes the state in one EDT event.
 * So a [show] and a [hide] that race run one after the other, and the state always holds the owner frame that exists.
 */
@ApiStatus.Internal
@Service(Service.Level.APP)
class MacNoFrameMenuBar(private val coroutineScope: CoroutineScope) {
  /** The frameless menu that shows now. EDT only. */
  private var shownMenu: ShownMenu? = null

  /** Tells whether the application can show the frameless menu: macOS, a UI, and the native screen menu. */
  fun isSupported(): Boolean {
    // the last check loads the native library, so it runs only when the other checks pass
    return OS.CURRENT == OS.macOS && !ApplicationManager.getApplication().isHeadlessEnvironment && Menu.isJbScreenMenuEnabled()
  }

  /**
   * Shows the frameless menu.
   *
   * The function does nothing when [isSupported] is false, when the menu shows already, or when a project frame exists.
   * So call it after the window manager releases the last project frame.
   * The items appear in the system menu after the first fill of the menu, which runs asynchronously.
   */
  suspend fun show() {
    withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
      showOnEdt()
    }
  }

  /**
   * Hides the frameless menu and disposes its owner frame. The function does nothing when the menu is hidden.
   * The system menu keeps the items of the menu until a frame installs the items of its own menu.
   */
  suspend fun hide() {
    withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
      hideOnEdt()
    }
  }

  @RequiresEdt
  private fun showOnEdt() {
    if (shownMenu != null || !isSupported() || hasProjectFrame()) {
      return
    }

    val menu = ShownMenu(owner = JFrame(), scope = coroutineScope.childScope("MacNoFrameMenuBar"))
    shownMenu = menu
    var isCreated = false
    try {
      createMacMenuBar(coroutineScope = menu.scope, component = menu.owner.rootPane, frame = menu.owner, frameless = true) {
        createNoProjectFrameMenuActionGroup()
      }
      val connection = ApplicationManager.getApplication().messageBus.connect(menu.scope)
      connection.subscribe(WindowManagerListener.TOPIC, object : WindowManagerListener {
        // the window manager publishes the event on the EDT
        override fun onFramesChanged() {
          if (hasProjectFrame()) {
            hideOnEdt()
          }
        }
      })
      isCreated = true
    }
    finally {
      if (!isCreated) {
        hideOnEdt()
      }
    }
  }

  @RequiresEdt
  private fun hideOnEdt() {
    val menu = shownMenu ?: return
    shownMenu = null
    // the end of the scope disposes the native peer of the menu and the connection of the listener
    menu.scope.cancel()
    menu.owner.dispose()
  }

  private fun hasProjectFrame(): Boolean = WindowManagerEx.getInstanceEx().projectFrameHelpers.isNotEmpty()

  /** The owner frame of a frameless menu and the scope that the menu lives in. */
  private class ShownMenu(@JvmField val owner: JFrame, @JvmField val scope: CoroutineScope)

  companion object {
    @JvmStatic
    fun getInstance(): MacNoFrameMenuBar = service()
  }
}
