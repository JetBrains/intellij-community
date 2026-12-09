// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.welcomeScreen.recentProjects

import com.intellij.ide.projectNotFoundMessage
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.wm.impl.welcomeScreen.projectActions.CopyProjectPathAction
import com.intellij.openapi.wm.impl.welcomeScreen.projectActions.RecentProjectsWelcomeScreenActionBase
import com.intellij.openapi.wm.impl.welcomeScreen.projectActions.RevealProjectDirAction
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A recent project with no path to display, see [RecentProjectItem.pathToDisplay]: the search does not find its row by the
 * path, and the actions that show the path are off for it.
 */
@TestApplication
@RunInEdt(writeIntent = false)
internal class RecentProjectItemPathToDisplayTest {
  @Test
  fun `a row shows its path unless the product gives none`() {
    assertThat(itemOf(PROJECT_PATH).pathToDisplay).endsWith("secret-directory")
    assertThat(itemOf(PROJECT_PATH).searchName()).contains("secret-directory").contains("Shown Name")

    val hidden = itemOf(PROJECT_PATH, showsPath = false)
    assertThat(hidden.pathToDisplay).isNull()
    assertThat(hidden.searchName()).doesNotContain("secret-directory").contains("Shown Name")
  }

  @Test
  fun `the actions that show the path are off for a row with no path to display`() {
    assertThat(isEnabled(CopyProjectPathAction(), itemOf(PROJECT_PATH))).isTrue()
    assertThat(isEnabled(CopyProjectPathAction(), itemOf(PROJECT_PATH, showsPath = false))).isFalse()
    assertThat(isVisible(RevealProjectDirAction(), itemOf(PROJECT_PATH))).isTrue()
    assertThat(isVisible(RevealProjectDirAction(), itemOf(PROJECT_PATH, showsPath = false))).isFalse()
  }

  @Test
  fun `the error for a missing project names a row with no path to display by its name`() {
    assertThat(projectNotFoundMessage(PROJECT_PATH, itemOf(PROJECT_PATH).pathToDisplay, "Shown Name")).contains("secret-directory")

    val hidden = itemOf(PROJECT_PATH, showsPath = false)
    assertThat(projectNotFoundMessage(PROJECT_PATH, hidden.pathToDisplay, hidden.displayName))
      .doesNotContain("secret-directory").contains("Shown Name")
  }

  private fun isEnabled(action: AnAction, item: RecentProjectItem): Boolean = updated(action, item).presentation.isEnabled

  private fun isVisible(action: AnAction, item: RecentProjectItem): Boolean = updated(action, item).presentation.isVisible

  private fun updated(action: AnAction, item: RecentProjectItem) = TestActionEvent.createTestEvent(
    action,
    SimpleDataContext.getSimpleContext(RecentProjectsWelcomeScreenActionBase.RECENT_PROJECT_SELECTED_ITEM_KEY, item),
  ).also(action::update)

  private fun itemOf(projectPath: String, showsPath: Boolean = true): RecentProjectItem {
    val item = RecentProjectItem(
      projectPath = projectPath,
      projectName = "name",
      displayName = "Shown Name",
      projectGroup = null,
      activationTimestamp = null,
    )
    return if (showsPath) item else item.copy(pathToDisplay = null)
  }
}

private const val PROJECT_PATH = "/no/such/place/secret-directory"
