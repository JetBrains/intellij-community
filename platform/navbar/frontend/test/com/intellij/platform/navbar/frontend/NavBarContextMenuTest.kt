// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend

import com.intellij.ide.navigationToolbar.AbstractNavBarModelExtension
import com.intellij.ide.navigationToolbar.NavBarModelExtension
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.EmptyAction
import com.intellij.openapi.util.Disposer
import com.intellij.platform.navbar.frontend.actions.NAV_BAR_CONTEXT_MENU_GROUP
import com.intellij.platform.navbar.frontend.actions.NavBarContextMenuActionGroup
import com.intellij.platform.navbar.frontend.actions.navBarContextMenuGroup
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

private const val EMPTY_GROUP_ID = "NavBarContextMenuTest.EmptyGroup"
private const val FILLED_GROUP_ID = "NavBarContextMenuTest.FilledGroup"
private const val COMPUTED_GROUP_ID = "NavBarContextMenuTest.ComputedGroup"
private const val PLACE = "NavBarContextMenuTest"
private val MENU_GROUP_ID = DataKey.create<String>("NavBarContextMenuTest.menuGroupId")

/** Which group gives the navigation bar its context menu, see [navBarContextMenuGroup], and how the menu takes the group. */
@TestApplication
internal class NavBarContextMenuTest {
  @Test
  fun `the bar shows no menu for a group with no child`(@TestDisposable disposable: Disposable) {
    val filledGroup = DefaultActionGroup(EmptyAction())
    registerGroup(EMPTY_GROUP_ID, DefaultActionGroup(), disposable)
    registerGroup(FILLED_GROUP_ID, filledGroup, disposable)
    ExtensionTestUtil.maskExtensions(NavBarModelExtension.EP_NAME, listOf(MenuGroupExtension()), disposable)

    assertNull(navBarContextMenuGroup(contextOf(EMPTY_GROUP_ID)), "A menu with no item would show only the filler item")
    assertSame(filledGroup, navBarContextMenuGroup(contextOf(FILLED_GROUP_ID)))
    assertNotNull(navBarContextMenuGroup(DataContext.EMPTY_CONTEXT), "With no answer of an extension, the bar shows the platform menu")
  }

  @Test
  fun `the bar shows the menu of a group that computes its children`(@TestDisposable disposable: Disposable) {
    val child = EmptyAction()
    val computedGroup = object : DefaultActionGroup() {
      override fun getChildren(e: AnActionEvent?): Array<AnAction> = arrayOf(child)
    }
    registerGroup(COMPUTED_GROUP_ID, computedGroup, disposable)
    ExtensionTestUtil.maskExtensions(NavBarModelExtension.EP_NAME, listOf(MenuGroupExtension()), disposable)

    assertEquals(0, computedGroup.childrenCount, "The group is registered with no child")
    assertSame(computedGroup, navBarContextMenuGroup(contextOf(COMPUTED_GROUP_ID)))
    assertEquals(listOf<AnAction>(child), childrenOf(NavBarContextMenuActionGroup(), contextOf(COMPUTED_GROUP_ID)))
  }

  @Test
  fun `the menu takes the group that the bar resolved and asks no extension again`(@TestDisposable disposable: Disposable) {
    val resolvedChild = EmptyAction()
    val extensionChild = EmptyAction()
    val extension = MenuGroupExtension()
    registerGroup(FILLED_GROUP_ID, DefaultActionGroup(extensionChild), disposable)
    ExtensionTestUtil.maskExtensions(NavBarModelExtension.EP_NAME, listOf(extension), disposable)
    val menu = NavBarContextMenuActionGroup()

    val resolved = contextOf(FILLED_GROUP_ID, resolvedGroup = DefaultActionGroup(resolvedChild))
    assertEquals(listOf<AnAction>(resolvedChild), childrenOf(menu, resolved))
    assertEquals(0, extension.callCount.get(), "The bar asked the extensions before it showed the menu")

    assertEquals(listOf<AnAction>(extensionChild), childrenOf(menu, contextOf(FILLED_GROUP_ID)))
    assertEquals(1, extension.callCount.get(), "A caller that gives no group gets the group of the extensions")
  }
}

/** Names the group that the data context holds, as an extension of a product does for its own data. */
private class MenuGroupExtension : AbstractNavBarModelExtension() {
  val callCount = AtomicInteger()

  override fun getPresentableText(`object`: Any?): String? = null

  override fun getPopupMenuGroup(dataContext: DataContext): String? {
    callCount.incrementAndGet()
    return dataContext.getData(MENU_GROUP_ID)
  }
}

private fun contextOf(groupId: String, resolvedGroup: ActionGroup? = null): DataContext = DataContext { dataId ->
  when {
    MENU_GROUP_ID.`is`(dataId) -> groupId
    NAV_BAR_CONTEXT_MENU_GROUP.`is`(dataId) -> resolvedGroup
    else -> null
  }
}

private fun childrenOf(menu: ActionGroup, context: DataContext): List<AnAction> {
  val event = AnActionEvent.createEvent(menu, context, null, PLACE, ActionUiKind.NONE, null)
  return menu.getChildren(event).asList()
}

private fun registerGroup(id: String, group: ActionGroup, disposable: Disposable) {
  val actionManager = ActionManager.getInstance()
  actionManager.registerAction(id, group)
  Disposer.register(disposable) { actionManager.unregisterAction(id) }
}
