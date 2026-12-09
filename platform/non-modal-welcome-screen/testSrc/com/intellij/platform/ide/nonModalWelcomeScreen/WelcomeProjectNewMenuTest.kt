// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen

import com.intellij.ide.actions.NewActionGroup
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles.markAsWelcomeProject
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

private const val WELCOME_NEW_IN_MENU_GROUP_ID = "NonModalWelcomeNewInMenuGroup"

/**
 * Checks which actions the New submenu of the File menu shows in a welcome project.
 */
@TestApplication
internal class WelcomeProjectNewMenuTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private val projectFixture = projectFixture()

  @Test
  fun `welcome project shows only the group of the product in the main menu`() {
    val project = projectFixture.get()
    markAsWelcomeProject(project, disposable)
    val group = registerWelcomeGroup()

    assertEquals(listOf<AnAction>(group), newSubmenuActions(project, ActionPlaces.MAIN_MENU))
  }

  @Test
  fun `welcome project keeps the platform actions when the product registers no group`() {
    val project = projectFixture.get()
    val platformActions = newSubmenuActions(project, ActionPlaces.MAIN_MENU)
    markAsWelcomeProject(project, disposable)

    assertEquals(platformActions, newSubmenuActions(project, ActionPlaces.MAIN_MENU))
  }

  @Test
  fun `welcome project keeps the platform actions outside the main menu`() {
    val project = projectFixture.get()
    markAsWelcomeProject(project, disposable)
    val group = registerWelcomeGroup()

    assertFalse(group in newSubmenuActions(project, ActionPlaces.PROJECT_VIEW_POPUP))
  }

  @Test
  fun `regular project keeps the platform actions`() {
    val group = registerWelcomeGroup()

    assertFalse(group in newSubmenuActions(projectFixture.get(), ActionPlaces.MAIN_MENU))
  }

  private fun registerWelcomeGroup(): ActionGroup {
    val group = DefaultActionGroup()
    val actionManager = ActionManager.getInstance()
    actionManager.registerAction(WELCOME_NEW_IN_MENU_GROUP_ID, group)
    Disposer.register(disposable) { actionManager.unregisterAction(WELCOME_NEW_IN_MENU_GROUP_ID) }
    return group
  }

  private fun newSubmenuActions(project: Project, place: String): List<AnAction> {
    val dataContext = SimpleDataContext.getProjectContext(project)
    val event = AnActionEvent.createEvent(dataContext, null, place, ActionUiKind.NONE, null)
    return NewActionGroup().getChildren(event).toList()
  }
}
