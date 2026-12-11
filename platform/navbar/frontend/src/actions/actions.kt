// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend.actions

import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.readAction
import com.intellij.ui.awt.RelativePoint
import java.awt.Component
import java.awt.Point
import javax.swing.JComponent

private const val NAV_BAR_CONTEXT_MENU_GROUP_ID = "NavBarContextMenu"

fun navBarContextMenuActionGroup(): ActionGroup {
  return requireNotNull(ActionUtil.getActionGroup(NAV_BAR_CONTEXT_MENU_GROUP_ID)) {
    "$NAV_BAR_CONTEXT_MENU_GROUP_ID group must be registered"
  }
}

/**
 * Shows the context menu of the navigation bar at the point ([x], [y]) of [component]. The actions of the menu take
 * their data from [target]. The bar shows no menu when it has none for this data, see [navBarContextMenuGroup].
 *
 * The bar resolves the group of the menu one time, on a background thread, and gives the group to the menu, see
 * [NAV_BAR_CONTEXT_MENU_GROUP].
 */
internal fun showNavBarContextMenu(component: Component, target: JComponent, x: Int, y: Int) {
  val dataContext = Utils.createAsyncDataContext(DataManager.getInstance().getDataContext(target))
  val group = Utils.computeWithProgressIcon(RelativePoint(component, Point(x, y)), component, ActionPlaces.NAVIGATION_BAR_POPUP) {
    readAction { navBarContextMenuGroup(dataContext) }
  } ?: return
  val menu = ActionManager.getInstance().createActionPopupMenu(ActionPlaces.NAVIGATION_BAR_POPUP, navBarContextMenuActionGroup())
  menu.setDataContext {
    CustomizedDataContext.withSnapshot(dataContext) { sink -> sink[NAV_BAR_CONTEXT_MENU_GROUP] = group }
  }
  menu.component.show(component, x, y)
}
