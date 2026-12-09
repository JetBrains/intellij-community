// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.ide.customization.backend.welcomeScreen

import com.intellij.ide.IdeView
import com.intellij.ide.actions.ImportModuleAction
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.welcomeScreen.WelcomeUtils
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ui.configuration.actions.NewModuleAction
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiManager
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Checks the New submenu of the File menu in the Home project of IntelliJ IDEA.
 */
@TestApplication
@RunInEdt
internal class IdeaWelcomeProjectNewMenuTest {
  private val homeProjectFixture = projectFixture(openProjectTask = OpenProjectTask {
    projectName = IdeaWelcomeScreenProjectProvider().getWelcomeScreenProjectName()
  })
  private val regularProjectFixture = projectFixture()

  @Test
  fun `New submenu of the File menu shows the project actions and the file actions of the New popup`() {
    val context = SimpleDataContext.getProjectContext(homeProject())
    val popupProjectActions = visibleActionIds(context, "NonModalWelcomeNewProjectGroup", ActionPlaces.PROJECT_WIDGET_POPUP)
    val popupActions = visibleActionIds(context, "NonModalWelcomeScreen.LeftTabActions.New", ActionPlaces.PROJECT_WIDGET_POPUP)
    val popupFileActions = popupActions - popupProjectActions.toSet()
    assertFalse(popupFileActions.isEmpty())

    val projectActions = visibleActionIds(context, "NewProjectOrModuleGroup", ActionPlaces.MAIN_MENU)
    val pluginActions = visibleActionIds(context, "NonModalWelcomeNewInMenuPluginsGroup", ActionPlaces.MAIN_MENU)
    assertEquals(projectActions + popupFileActions + pluginActions,
                 visibleActionIds(context, "NewElementInMenuGroup", ActionPlaces.MAIN_MENU))
  }

  @Test
  fun `New submenu of the File menu does not depend on the focused component`() {
    val homeProject = homeProject()
    val noSelection = SimpleDataContext.getProjectContext(homeProject)
    val directorySelection = directoryContext(homeProject)
    // The platform actions of the New group depend on the selection. The menu of the Home project must not show them.
    assertNotEquals(visibleActionIds(noSelection, "WeighingNewGroup", ActionPlaces.MAIN_MENU),
                    visibleActionIds(directorySelection, "WeighingNewGroup", ActionPlaces.MAIN_MENU))

    assertEquals(visibleActionIds(noSelection, "NewElementInMenuGroup", ActionPlaces.MAIN_MENU),
                 visibleActionIds(directorySelection, "NewElementInMenuGroup", ActionPlaces.MAIN_MENU))
  }

  @Test
  fun `module actions are visible only outside the Home project`() {
    val homeProject = homeProject()
    assertFalse(isVisible(NewModuleAction(), homeProject))
    assertFalse(isVisible(ImportModuleAction(), homeProject))

    val regularProject = regularProjectFixture.get()
    assertTrue(isVisible(NewModuleAction(), regularProject))
    assertTrue(isVisible(ImportModuleAction(), regularProject))
  }

  private fun homeProject(): Project {
    val project = homeProjectFixture.get()
    assertTrue(WelcomeUtils.isWelcomeProject(project))
    return project
  }

  /**
   * Returns the context of a component that has a directory of the [project] as its selection.
   * The editor of a file and the Project view give such a context.
   */
  private fun directoryContext(project: Project): DataContext {
    val projectDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(Path.of(project.basePath!!))!!
    val directory = runReadAction { PsiManager.getInstance(project).findDirectory(projectDir)!! }
    val ideView = object : IdeView {
      override fun getDirectories(): Array<PsiDirectory> = arrayOf(directory)
      override fun getOrChooseDirectory(): PsiDirectory = directory
    }
    return SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(CommonDataKeys.VIRTUAL_FILE, projectDir)
      .add(LangDataKeys.IDE_VIEW, ideView)
      .build()
  }

  private fun visibleActionIds(dataContext: DataContext, groupId: String, place: String): List<String> {
    val actionManager = ActionManager.getInstance()
    val group = actionManager.getAction(groupId) as ActionGroup
    val uiKind = if (place == ActionPlaces.MAIN_MENU) ActionUiKind.MAIN_MENU else ActionUiKind.POPUP
    return Utils.expandActionGroup(group, PresentationFactory(), dataContext, place, uiKind).mapNotNull(actionManager::getId)
  }

  private fun isVisible(action: AnAction, project: Project): Boolean {
    val dataContext = SimpleDataContext.getProjectContext(project)
    val event = AnActionEvent.createEvent(dataContext, null, ActionPlaces.MAIN_MENU, ActionUiKind.MAIN_MENU, null)
    action.update(event)
    return event.presentation.isVisible
  }
}
