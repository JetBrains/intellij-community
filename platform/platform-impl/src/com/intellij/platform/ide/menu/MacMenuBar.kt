// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.menu

import com.intellij.diagnostic.runActivity
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.util.Disposer
import com.intellij.ui.mac.screenmenu.MenuBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import javax.swing.JComponent
import javax.swing.JFrame

/**
 * Creates the native main menu of [frame]. The menu lives until [coroutineScope] completes.
 *
 * A [frameless] menu has a [frame] that never shows.
 * Such a menu installs its items into the system menu while [frame] is not active.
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
 * The main menu group of macOS for a state with no project frame: the File group and the Help group.
 * The Welcome screen frame and [MacNoFrameMenuBar] show this group.
 */
internal suspend fun createNoProjectFrameMenuActionGroup(): ActionGroup {
  val manager = serviceAsync<ActionManager>()
  return DefaultActionGroup(manager.getAction(IdeActions.GROUP_FILE), manager.getAction(IdeActions.GROUP_HELP_MENU))
}
