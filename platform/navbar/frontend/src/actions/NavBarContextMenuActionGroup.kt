// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend.actions

import com.intellij.ide.navigationToolbar.NavBarModelExtension
import com.intellij.ide.ui.customization.CustomActionsSchema
import com.intellij.openapi.actionSystem.ActionClassMetaData
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions

/**
 * The context menu of the navigation bar: the items of the group of [navBarContextMenuGroup]. The bar gives the menu the
 * group that it resolved before, see [NAV_BAR_CONTEXT_MENU_GROUP]. Another caller gives no group, so the menu resolves
 * the group from the data of the event.
 */
internal class NavBarContextMenuActionGroup : ActionGroup() {

  override fun getChildren(e: AnActionEvent?): Array<AnAction> {
    if (e == null) {
      return EMPTY_ARRAY
    }
    val group = e.getData(NAV_BAR_CONTEXT_MENU_GROUP)
                ?: navBarContextMenuGroup(e.dataContext)
                ?: return EMPTY_ARRAY
    return group.getChildren(e)
  }
}

/**
 * The group that the navigation bar resolved for the context menu that it shows, see [showNavBarContextMenu]. With this
 * data, [NavBarContextMenuActionGroup] asks no extension again.
 */
internal val NAV_BAR_CONTEXT_MENU_GROUP: DataKey<ActionGroup> = DataKey.create("NavBar.contextMenuGroup")

/**
 * The group whose items the navigation bar shows as its context menu for [dataContext], or `null` when the bar shows no
 * menu. An extension names the group through [NavBarModelExtension.getPopupMenuGroup].
 *
 * The bar shows no menu for a [DefaultActionGroup] that is registered with no child and keeps the `getChildren` of that
 * class: a menu with no item would show only the filler item of the platform. A group that computes its children keeps
 * its menu.
 *
 * An extension can read PSI from [dataContext], so call this on a background thread in a read action.
 */
internal fun navBarContextMenuGroup(dataContext: DataContext): ActionGroup? {
  val group = CustomActionsSchema.getInstance().getCorrectedAction(contextMenuActionGroupId(dataContext)) as ActionGroup?
              ?: return null
  val hasNoItem = group is DefaultActionGroup && ActionClassMetaData.isDefaultGetChildren(group) && group.childrenCount == 0
  return if (hasNoItem) null else group
}

private fun contextMenuActionGroupId(dataProvider: DataContext): String {
  for (modelExtension in NavBarModelExtension.EP_NAME.extensionList) {
    return modelExtension.getPopupMenuGroup(dataProvider)
           ?: continue
  }
  return IdeActions.GROUP_NAVBAR_POPUP
}
