// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.menu

import com.intellij.diagnostic.runActivity
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.util.Disposer
import com.intellij.ui.mac.screenmenu.Menu
import com.intellij.ui.mac.screenmenu.MenuBar
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent
import javax.swing.JFrame

/**
 * Creates the native main menu of [frame]. The menu lives until [coroutineScope] completes.
 *
 * A [frameless] menu has a [frame] that never shows, see [FramelessMacMenuBar].
 */
internal fun createMacMenuBar(
  coroutineScope: CoroutineScope,
  component: JComponent,
  frame: JFrame,
  frameless: Boolean = false,
  mainMenuActionGroupProvider: suspend () -> ActionGroup?,
): ActionAwareIdeMenuBar {
  val flavor = object : IdeMenuFlavor {
    override fun updateAppMenu() {
      doUpdateAppMenu()
    }
  }

  val facade = object : IdeMenuBarHelper.MenuBarImpl {
    override val frame: JFrame
      get() = frame
    override val coroutineScope: CoroutineScope
      get() = coroutineScope
    override val component: JComponent
      get() = component

    override fun updateGlobalMenuRoots() {
    }

    override suspend fun getMainMenuActionGroup() = mainMenuActionGroupProvider()
  }

  val screenMenuPeer = runActivity("ide menu bar init") { MenuBar("MainMenu", frame, frameless) }
  val menuBarHelper = PeerBasedIdeMenuBarHelper(screenMenuPeer = screenMenuPeer, flavor = flavor, menuBar = facade)

  coroutineScope.coroutineContext.job.invokeOnCompletion {
    Disposer.dispose(screenMenuPeer)
  }
  return menuBarHelper
}

/**
 * The native main menu of an application that runs with no project frame on macOS.
 *
 * The menu has an owner frame that never shows, because each menu item and each fill of the menu takes a frame.
 * A menu installs its items into the system menu only while its frame is active. This menu installs them with no active frame.
 * A frame that becomes active later installs the items of its own menu in their place.
 */
@ApiStatus.Internal
object FramelessMacMenuBar {
  /**
   * Creates the menu with the group of [mainMenuActionGroupProvider]. The menu lives until [coroutineScope] completes.
   *
   * The caller checks [Menu.isJbScreenMenuEnabled] first, and it disposes [owner] when [coroutineScope] completes.
   */
  @RequiresEdt
  fun create(coroutineScope: CoroutineScope, owner: JFrame, mainMenuActionGroupProvider: suspend () -> ActionGroup?) {
    createMacMenuBar(
      coroutineScope = coroutineScope,
      component = owner.rootPane,
      frame = owner,
      frameless = true,
      mainMenuActionGroupProvider = mainMenuActionGroupProvider,
    )
  }
}