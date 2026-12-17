// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.platform.projectView.actions.ProjectViewActionSupport
import com.intellij.platform.projectView.window.ProjectViewToolWindowService
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.unregisterService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Tests the actions of the Project View options menu when the split Project View is on and its frontend module is not loaded.
 *
 * Only the frontend module registers [ProjectViewToolWindowService], so the test removes this service from its own project.
 * The removal has no rollback, so the project must not be shared with other tests.
 */
@TestApplication
@RegistryKey(key = "project.view.toolwindow.split.monolith", value = "true")
internal class ProjectViewActionsWithoutToolWindowServiceTest {
  private val projectFixture = projectFixture()
  private val project: Project get() = projectFixture.get()

  @Test
  fun `the options actions hide and do not throw without the tool window service`(): Unit = timeoutRunBlocking {
    project.unregisterService(ProjectViewToolWindowService::class.java)
    val dataContext = SimpleDataContext.getProjectContext(project)
    val actions = collectActions(OPTIONS_GROUP_ID)
    val sharedActionIds = actions.filter { it.action.javaClass.packageName == SHARED_ACTIONS_PACKAGE }.map { it.id }
    assertThat(sharedActionIds).contains("ProjectView.ShowLibraryContents", "ProjectView.SortByName", "ProjectView.FileNesting")

    val failures = LinkedHashMap<String, Exception>()
    val visibleSharedActionIds = ArrayList<String>()
    for ((id, action) in actions) {
      val event = TestActionEvent.createTestEvent(action, dataContext)
      val failure = updateAction(action, event)
      if (failure != null) {
        failures[id] = failure
      }
      else if (id in sharedActionIds && event.presentation.isVisible) {
        visibleSharedActionIds += id
      }
    }

    if (failures.isNotEmpty()) {
      val error = AssertionError("The update of these actions threw: ${failures.keys}")
      failures.values.forEach(error::addSuppressed)
      throw error
    }
    assertThat(visibleSharedActionIds).isEmpty()
  }

  /**
   * Updates the [action] on its update thread.
   * Returns the exception of the update, or `null` if the update completed.
   */
  private suspend fun updateAction(action: AnAction, event: AnActionEvent): Exception? {
    try {
      when (action.actionUpdateThread) {
        ActionUpdateThread.BGT -> readAction { action.update(event) }
        ActionUpdateThread.EDT -> withContext(Dispatchers.EDT) { action.update(event) }
      }
      return null
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      return e
    }
  }

  /**
   * Returns the group with the [groupId] and all its actions and subgroups, without the separators.
   */
  private fun collectActions(groupId: String): List<IdentifiedAction> {
    val actionManager = ActionManager.getInstance()
    val result = ArrayList<IdentifiedAction>()
    fun visit(action: AnAction) {
      result += IdentifiedAction(actionManager.getId(action) ?: action.toString(), action)
      if (action is DefaultActionGroup) {
        for (child in action.getChildren(actionManager)) {
          if (child !is Separator) {
            visit(child)
          }
        }
      }
    }
    visit(checkNotNull(actionManager.getAction(groupId)) { "No action group $groupId" })
    return result
  }

  private data class IdentifiedAction(val id: String, val action: AnAction)
}

private const val OPTIONS_GROUP_ID = "ProjectView.ToolWindow.SecondaryActions"

/**
 * The package of the actions that the shared Project View module registers in the options menu.
 * The menu also has actions of other modules, and they can stay visible.
 */
private val SHARED_ACTIONS_PACKAGE: String = ProjectViewActionSupport::class.java.packageName
