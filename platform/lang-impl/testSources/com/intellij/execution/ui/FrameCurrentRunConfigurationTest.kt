// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.ExecutionManager
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ChooseRunConfigurationPopup
import com.intellij.execution.actions.RunConfigurationsComboBoxAction
import com.intellij.execution.actions.StopAction
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.UnknownConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.FakeConfigurationFactory
import com.intellij.execution.impl.FakeProcessHandler
import com.intellij.execution.process.ProcessHandler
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
import com.intellij.openapi.actionSystem.ExecutionDataKeys
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UI
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import javax.swing.JPanel
import kotlin.io.path.createDirectories

/** The current run configuration of a frame with guests, see [FrameRunConfigurations.currentRunProjectOf]. */
@TestApplication
internal class FrameCurrentRunConfigurationTest {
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
  fun `a frame with one run project has the selected configuration of that project`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    assertThat(FrameRunConfigurations.currentConfigurationOf(alone)).isNull()

    val configuration = addConfiguration(alone, "alone-app", select = true)
    select(configuration)

    assertThat(FrameRunConfigurations.currentRunProjectOf(alone)).isSameAs(alone)
    assertThat(FrameRunConfigurations.currentConfigurationOf(alone)).isSameAs(configuration)
  }

  @Test
  fun `without a choice the frame follows its active project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app", select = true)
    val guestApp = addConfiguration(guest, "guest-app", select = true)

    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(guest)).isSameAs(ownerApp)
    activate(guest)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(guestApp)
  }

  @Test
  fun `a pick makes its project the current run project while another project is active`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    addConfiguration(owner, "owner-app", select = true)
    addConfiguration(first, "first-app", select = true)
    val secondApp = addConfiguration(second, "second-app", select = false)
    activate(first)

    select(secondApp)

    assertThat(RunManager.getInstance(second).selectedConfiguration).isSameAs(secondApp)
    for (project in listOf(owner, first, second)) {
      assertThat(FrameRunConfigurations.currentRunProjectOf(project)).describedAs("asked for ${project.name}").isSameAs(second)
      assertThat(FrameRunConfigurations.currentConfigurationOf(project)).isSameAs(secondApp)
    }
    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(first)).describedAs("the choice stays on a project switch").isSameAs(secondApp)
  }

  @Test
  fun `the Run action shows the current run configuration of the frame, not of the active project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addConfiguration(owner, "owner-app", select = true)
    val guestApp = addConfiguration(guest, "guest-app", select = false)
    activate(owner)
    select(guestApp)
    // the action is disabled, with its template text, while the project of the configuration is dumb
    IndexingTestUtil.suspendUntilIndexesAreReady(guest)

    val run = ActionManager.getInstance().getAction(IdeActions.ACTION_DEFAULT_RUNNER)
    val event = eventOf(run, owner)
    Utils.initUpdateSession(event)
    withContext(Dispatchers.EDT) { run.update(event) }

    assertThat(event.presentation.text).contains("guest-app").doesNotContain("owner-app")
  }

  @Test
  fun `a selection that the user did not make keeps the current run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val firstApp = addConfiguration(first, "first-app", select = false)
    addConfiguration(owner, "owner-app", select = true)
    select(firstApp)

    // a project that joins the frame loads its selected configuration
    val second = openGuest("second", owner)
    addConfiguration(second, "second-app", select = true)
    activate(second)

    assertThat(FrameRunConfigurations.currentConfigurationOf(second)).isSameAs(firstApp)
  }

  @Test
  fun `the frame follows its active project after the current run project left`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    val ownerApp = addConfiguration(owner, "owner-app", select = true)
    val firstApp = addConfiguration(first, "first-app", select = false)
    val secondApp = addConfiguration(second, "second-app", select = true)
    select(firstApp)
    activate(second)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(firstApp)

    withContext(Dispatchers.IO) { PlatformTestUtil.forceCloseProjectWithoutSaving(first) }

    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(secondApp)
    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(second)).isSameAs(ownerApp)
  }

  @Test
  fun `Current File follows the active project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app", select = true)
    // A new project with no selected configuration selects its first managed configuration after its first VFS refresh.
    // That selection can come after the pick of "Current File". An unknown configuration is not managed.
    val guestApp = addConfiguration(guest, "guest-app", select = false, factory = UnknownConfigurationType.getInstance())
    select(guestApp)
    activate(guest)

    val currentFile = RunConfigurationsComboBoxAction.RunCurrentFileAction()
    withContext(Dispatchers.EDT) { currentFile.actionPerformed(eventOf(currentFile, guest)) }

    assertThat(RunManager.getInstance(guest).selectedConfiguration).isNull()
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).describedAs("the active project runs its current file").isNull()
    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(guest)).isSameAs(ownerApp)
  }

  @Test
  fun `a pick in the remaining project drops the choice of a guest that left`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app", select = true)
    val guestApp = addConfiguration(guest, "guest-app", select = false)
    select(guestApp)
    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(guestApp)
    withContext(Dispatchers.IO) { PlatformTestUtil.forceCloseProjectWithoutSaving(guest) }

    select(ownerApp)

    // the guest joins the frame again at the same path, and its selected configuration is not a pick
    val guestAgain = openGuest("guest", owner)
    addConfiguration(guestAgain, "guest-app", select = true)
    // with an active guest, a stale choice and no choice give the same configuration
    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner))
      .describedAs("a stale choice of the guest gives the configuration of the guest")
      .isSameAs(ownerApp)
  }

  @Test
  fun `a start from the Run chooser makes its project the current run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app", select = false)
    val guestApp = addConfiguration(guest, "guest-app", select = false)
    select(ownerApp)
    activate(owner)

    withContext(Dispatchers.EDT) {
      val item = ChooseRunConfigurationPopup.ItemWrapper.wrap(guest, guestApp)
      item.perform(guest, NoRunnerExecutor, SimpleDataContext.getProjectContext(guest))
    }

    assertThat(RunManager.getInstance(guest).selectedConfiguration).isSameAs(guestApp)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(guestApp)
  }

  @Test
  fun `Stop from the menu and from a shortcut asks the current run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addConfiguration(owner, "owner-app", select = true)
    val guestApp = addConfiguration(guest, "guest-app", select = false)
    select(guestApp)
    activate(owner)
    val stop = ActionManager.getInstance().getAction(IdeActions.ACTION_STOP_PROGRAM)

    for (place in listOf(ActionPlaces.MAIN_MENU, ActionPlaces.KEYBOARD_SHORTCUT)) {
      assertThat(StopAction.getProjectToStopIn(eventOf(stop, owner, place))).describedAs("at the place '$place'").isSameAs(guest)
    }
    // a run tool window gives its descriptor, and the user stops the process of that tool window
    val inRunToolWindow = eventOf(stop, owner, descriptor = descriptorOf("owner-app"))
    assertThat(StopAction.getProjectToStopIn(inRunToolWindow)).isSameAs(owner)
  }

  @Test
  fun `Stop in the main menu is enabled for a process of the current run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addConfiguration(owner, "owner-app", select = true)
    val guestApp = addConfiguration(guest, "guest-app", select = false)
    select(guestApp)
    activate(owner)
    showRunningProcess(guest, "guest-app")

    val stop = ActionManager.getInstance().getAction(IdeActions.ACTION_STOP_PROGRAM)
    val event = eventOf(stop, owner)
    withContext(Dispatchers.EDT) { stop.update(event) }

    assertThat(event.presentation.isEnabled).describedAs("the guest has a process, and the owner has none").isTrue()
    assertThat(event.presentation.text).contains("guest-app")
  }

  private suspend fun select(configuration: RunnerAndConfigurationSettings) {
    val action = RunConfigurationsComboBoxAction.SelectConfigAction(configuration.configuration.project, configuration)
    withContext(Dispatchers.EDT) { action.actionPerformed(eventOf(action, configuration.configuration.project)) }
  }

  /**
   * Shows a running process with [name] in the Run tool window of [project].
   * The test adds the content, because the run content manager shows no content in the unit test mode.
   */
  private suspend fun showRunningProcess(project: Project, name: String) {
    val descriptor = descriptorOf(name, FakeProcessHandler(false))
    withContext(Dispatchers.EDT) {
      // the Stop action reads the processes of a project from these services only when they exist
      ExecutionManager.getInstance(project)
      RunContentManager.getInstance(project)
      val content = ContentFactory.getInstance().createContent(JPanel(), name, false)
      content.putUserData(RunContentDescriptor.DESCRIPTOR_KEY, descriptor)
      val toolWindowManager = ToolWindowManager.getInstance(project)
      val runToolWindow = toolWindowManager.getToolWindow(ToolWindowId.RUN)
                          ?: toolWindowManager.registerToolWindow(RegisterToolWindowTask(id = ToolWindowId.RUN))
      runToolWindow.contentManager.addContent(content)
    }
  }

  /** A run content descriptor with [name]. The test disposable disposes it. */
  private suspend fun descriptorOf(name: String, process: ProcessHandler? = null): RunContentDescriptor = withContext(Dispatchers.UI) {
    RunContentDescriptor(null, process, JPanel(), name).also { Disposer.register(disposable, it) }
  }

  private fun addConfiguration(
    project: Project,
    name: String,
    select: Boolean,
    factory: ConfigurationFactory = FakeConfigurationFactory.INSTANCE,
  ): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstance(project)
    val configuration = runManager.createConfiguration(name, factory)
    runManager.addConfiguration(configuration)
    if (select) {
      runManager.selectedConfiguration = configuration
    }
    return configuration
  }

  private fun activate(project: Project) {
    WindowManagerEx.getInstanceEx().setActiveProject(project)
  }

  private fun eventOf(
    action: AnAction,
    project: Project,
    place: String = ActionPlaces.MAIN_MENU,
    descriptor: RunContentDescriptor? = null,
  ): AnActionEvent {
    val context = DataContext { dataId ->
      when {
        CommonDataKeys.PROJECT.`is`(dataId) -> project
        ExecutionDataKeys.RUN_CONTENT_DESCRIPTOR.`is`(dataId) -> descriptor
        else -> null
      }
    }
    return AnActionEvent.createEvent(action, context, null, place, ActionUiKind.NONE, null)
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

/**
 * An executor that no program runner knows, so a start with it starts no process.
 * The Run executor has a program runner for each configuration.
 */
private object NoRunnerExecutor : DefaultRunExecutor() {
  override fun getId(): String = "FrameCurrentRunConfigurationTest"
}
