// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.impl.FakeConfigurationFactory
import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameProjectOrderProvider
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories

/** The run projects of a frame with guests, see [FrameRunConfigurations.runProjectsOf]. */
@TestApplication
internal class FrameRunConfigurationsTest {
  private val directoryFixture = tempPathFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @AfterEach
  fun closeProjects() {
    // a frame guest closes before the owner of its frame
    for (project in ProjectManager.getInstance().openProjects.sortedByDescending(IdeFrameGuests::isFrameGuest)) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  @Test
  fun `a project with a frame of its own is the only run project`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")

    assertThat(FrameRunConfigurations.runProjectsOf(alone)).containsExactly(alone)
  }

  @Test
  fun `the frame owner and its guests are the run projects`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    val other = openOwner("other")

    for (project in listOf(owner, first, second)) {
      assertThat(FrameRunConfigurations.runProjectsOf(project)).describedAs("asked for ${project.name}").containsExactly(owner, first, second)
    }
    assertThat(FrameRunConfigurations.runProjectsOf(other)).containsExactly(other)
  }

  @Test
  fun `a frame owner without run configurations of its own is no run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    val other = openOwner("other")
    suppressRunConfigurationsOf(owner)

    assertThat(FrameRunConfigurations.runProjectsOf(owner)).containsExactly(first, second)
    assertThat(FrameRunConfigurations.runProjectsOf(second)).containsExactly(first, second)
    assertThat(FrameRunConfigurations.runProjectsOf(other)).containsExactly(other)
  }

  @Test
  fun `a frame owner without run configurations and without guests has no run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    suppressRunConfigurationsOf(owner)

    assertThat(FrameRunConfigurations.runProjectsOf(owner)).isEmpty()
  }

  @Test
  fun `a frame without a run project offers no run configuration`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    suppressRunConfigurationsOf(owner)
    addSelectedConfiguration(owner, "owner-app")
    val actionIds = listOf(IdeActions.ACTION_EDIT_RUN_CONFIGURATIONS, "ChooseRunConfiguration")

    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isNull()
    for (actionId in actionIds) {
      assertThat(isEnabled(actionId, owner)).describedAs("$actionId without a run project").isFalse()
    }

    val guest = openGuest("guest", owner)
    val guestApp = addSelectedConfiguration(guest, "guest-app")

    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(guestApp)
    for (actionId in actionIds) {
      assertThat(isEnabled(actionId, owner)).describedAs("$actionId with a guest").isTrue()
    }
  }

  @Test
  fun `Edit Configurations is enabled without a project and disabled for a closed project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    assertThat(isEnabled(IdeActions.ACTION_EDIT_RUN_CONFIGURATIONS, guest)).isTrue()

    withContext(Dispatchers.IO) { PlatformTestUtil.forceCloseProjectWithoutSaving(guest) }

    assertThat(isEnabled(IdeActions.ACTION_EDIT_RUN_CONFIGURATIONS, guest)).describedAs("a closed project").isFalse()
    assertThat(isEnabled(IdeActions.ACTION_EDIT_RUN_CONFIGURATIONS, null)).describedAs("the templates of the default project").isTrue()
  }

  @Test
  fun `the run projects follow the project order of the frame`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    ExtensionTestUtil.maskExtensions(ProjectFrameProjectOrderProvider.EP_NAME, listOf(object : ProjectFrameProjectOrderProvider {
      override fun getProjectOrder(frameOwner: Project): List<Project>? = if (frameOwner === owner) listOf(second, owner, first) else null
    }), disposable)

    assertThat(FrameRunConfigurations.runProjectsOf(first)).containsExactly(second, owner, first)
  }

  @Test
  fun `a closed guest is no run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)

    withContext(Dispatchers.IO) { PlatformTestUtil.forceCloseProjectWithoutSaving(first) }

    assertThat(FrameRunConfigurations.runProjectsOf(owner)).containsExactly(owner, second)
  }

  private fun suppressRunConfigurationsOf(owner: Project) {
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
        return if (project === owner) setOf(ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS) else emptySet()
      }

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }), disposable)
  }

  /** Adds a configuration to [project], and makes it the selected configuration of the run manager of [project]. */
  private fun addSelectedConfiguration(project: Project, name: String): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstance(project)
    val configuration = runManager.createConfiguration(name, FakeConfigurationFactory.INSTANCE)
    runManager.addConfiguration(configuration)
    runManager.selectedConfiguration = configuration
    return configuration
  }

  /** Tells if the action with the id [actionId] is enabled for an event of the main menu with [project]. */
  private suspend fun isEnabled(actionId: String, project: Project?): Boolean {
    val action = ActionManager.getInstance().getAction(actionId)
    val event = eventOf(action, project)
    Utils.initUpdateSession(event)
    withContext(Dispatchers.EDT) { action.update(event) }
    return event.presentation.isEnabled
  }

  private fun eventOf(action: AnAction, project: Project?): AnActionEvent {
    val context = DataContext { dataId -> if (CommonDataKeys.PROJECT.`is`(dataId)) project else null }
    return AnActionEvent.createEvent(action, context, null, ActionPlaces.MAIN_MENU, ActionUiKind.NONE, null)
  }

  private suspend fun openOwner(name: String): Project {
    return open(directory(name), OpenProjectTask(createTestOpenProjectOptions()) { isNewProject = true })
  }

  private suspend fun openGuest(name: String, owner: Project): Project {
    return open(directory(name), OpenProjectTask(createTestOpenProjectOptions()) {
      isNewProject = true
      implOptions = OpenProjectImplOptions(frameOwner = owner)
    })
  }

  private suspend fun open(path: Path, options: OpenProjectTask): Project {
    return checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
  }

  private suspend fun directory(name: String): Path = withContext(Dispatchers.IO) {
    directoryFixture.get().resolve(name).createDirectories()
  }
}
