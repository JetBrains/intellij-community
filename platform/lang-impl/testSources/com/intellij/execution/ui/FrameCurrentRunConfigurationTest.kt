// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.ExecutionManager
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ChooseRunConfigurationPopup
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.actions.RunConfigurationsComboBoxAction
import com.intellij.execution.actions.StopAction
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.UnknownConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.FakeConfigurationFactory
import com.intellij.execution.impl.FakeProcessHandler
import com.intellij.execution.impl.FakeRunConfiguration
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
import com.intellij.openapi.actionSystem.ExecutionDataKeys
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.psi.PsiElement
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.UiInterceptors
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.nio.file.Path
import javax.swing.JList
import javax.swing.JPanel
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** The places where Stop works for the frame: the Run widget, the main menu and a shortcut. */
private val GLOBAL_PLACES = listOf(ActionPlaces.NEW_UI_RUN_TOOLBAR, ActionPlaces.MAIN_MENU, ActionPlaces.KEYBOARD_SHORTCUT)

private const val TERMINATION_TIMEOUT_MS = 5_000L

/**
 * The current run configuration of a frame with guests, see [FrameRunConfigurations.currentRunProjectOf],
 * and the Stop action of such a frame.
 */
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
  fun `without a choice the frame has the configuration of its first run project that has one`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val guestApp = addConfiguration(guest, "guest-app", select = true)
    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).describedAs("the owner has no configuration").isSameAs(guestApp)

    val ownerApp = addConfiguration(owner, "owner-app", select = true)

    for (active in listOf(guest, owner)) {
      activate(active)
      assertThat(FrameRunConfigurations.currentConfigurationOf(guest)).describedAs("the active project is ${active.name}").isSameAs(ownerApp)
    }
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
  fun `the classic selector shows the current run configuration of the frame, not of the active project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addConfiguration(owner, "owner-app", select = true)
    val guestApp = addConfiguration(guest, "guest-app", select = false)
    activate(owner)
    select(guestApp)

    val selector = ActionManager.getInstance().getAction("RunConfiguration")
    val event = eventOf(selector, owner, place = ActionPlaces.MAIN_TOOLBAR)
    Utils.initUpdateSession(event)
    withContext(Dispatchers.EDT) { selector.update(event) }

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
  fun `the frame has the configuration of its first run project after the current run project left`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    val ownerApp = addConfiguration(owner, "owner-app", select = true)
    val firstApp = addConfiguration(first, "first-app", select = false)
    addConfiguration(second, "second-app", select = true)
    select(firstApp)
    activate(second)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(firstApp)

    withContext(Dispatchers.IO) { PlatformTestUtil.forceCloseProjectWithoutSaving(first) }

    assertThat(FrameRunConfigurations.currentConfigurationOf(second)).describedAs("the active project is second").isSameAs(ownerApp)
  }

  @Test
  fun `Current File stays the pick of the frame on a switch of the active project`(): Unit = timeoutRunBlocking {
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
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isNull()
    activate(owner)
    assertThat(FrameRunConfigurations.currentConfigurationOf(guest)).describedAs("the active project has a selected configuration").isNull()
    assertThat(RunManager.getInstance(owner).selectedConfiguration).isSameAs(ownerApp)
  }

  @Test
  fun `Current File runs the file of the selected editor of the frame`(): Unit = timeoutRunBlocking {
    Registry.get("run.current.file.item.in.run.configurations.combobox").setValue(true, disposable)
    RunConfigurationProducer.EP_NAME.point.registerExtension(FileNameProducer(), disposable)
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    // no project has a configuration, so the frame runs the current file
    openInEditor(owner, "owner.txt")
    openInEditor(guest, "guest.txt")
    val run = ActionManager.getInstance().getAction(IdeActions.ACTION_DEFAULT_RUNNER)

    // the frame shows the editors of its active project
    for ((shown, fileName) in listOf(guest to "guest.txt", owner to "owner.txt")) {
      activate(shown)
      val event = eventOf(run, owner)
      Utils.initUpdateSession(event)
      withContext(Dispatchers.EDT) { runReadAction { run.update(event) } }

      assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isNull()
      assertThat(event.presentation.text).describedAs("the frame shows $fileName").contains(fileName)
      assertThat(FrameRunConfigurations.startProjectOf(owner)).describedAs("the process of $fileName").isSameAs(shown)
    }
  }

  @Test
  fun `Current File runs the file of a hidden guest while the frame shows its editors`(): Unit = timeoutRunBlocking {
    Registry.get("run.current.file.item.in.run.configurations.combobox").setValue(true, disposable)
    RunConfigurationProducer.EP_NAME.point.registerExtension(FileNameProducer(), disposable)
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val hidden = openGuest("hidden", owner)
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> = when {
        project === owner -> setOf(ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS)
        project === hidden -> setOf(ProjectFrameCapability.HIDDEN_FRAME_GUEST)
        else -> emptySet()
      }

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }), disposable)
    openInEditor(guest, "guest.txt")
    openInEditor(hidden, "hidden.txt")
    val run = ActionManager.getInstance().getAction(IdeActions.ACTION_DEFAULT_RUNNER)

    // the guest is the only run project of the frame, and the frame shows the editors of its active project
    for ((shown, fileName) in listOf(hidden to "hidden.txt", guest to "guest.txt")) {
      activate(shown)
      val event = eventOf(run, owner)
      Utils.initUpdateSession(event)
      withContext(Dispatchers.EDT) { runReadAction { run.update(event) } }

      assertThat(FrameRunConfigurations.runProjectsOf(owner)).describedAs("the selector lists no hidden guest").containsExactly(guest)
      assertThat(event.presentation.text).describedAs("the frame shows $fileName").contains(fileName)
      assertThat(FrameRunConfigurations.startProjectOf(owner)).describedAs("the process of $fileName").isSameAs(shown)
    }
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
  fun `Stop from the toolbar, the menu and a shortcut asks all run projects of the frame`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addConfiguration(owner, "owner-app", select = true)
    val guestApp = addConfiguration(guest, "guest-app", select = false)
    select(guestApp)
    activate(owner)
    val stop = stopAction()

    for (place in GLOBAL_PLACES) {
      assertThat(StopAction.getProjectsToStopIn(eventOf(stop, owner, place))).describedAs("at the place '$place'").containsExactly(owner, guest)
    }
    // a run tool window gives its descriptor, and the user stops the process of that tool window
    val inRunToolWindow = eventOf(stop, owner, descriptor = descriptorOf("owner-app"))
    assertThat(StopAction.getProjectsToStopIn(inRunToolWindow)).containsExactly(owner)
  }

  @Test
  fun `Stop of a frame without a run project asks the project of the event`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
        return if (project === owner) setOf(ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS) else emptySet()
      }

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }), disposable)
    assertThat(FrameRunConfigurations.runProjectsOf(owner)).isEmpty()

    assertThat(StopAction.getProjectsToStopIn(eventOf(stopAction(), owner))).containsExactly(owner)
  }

  @Test
  fun `Stop covers a process of a hidden guest, and no row names the hidden guest`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val hidden = openGuest("hidden", owner)
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> = when {
        project === owner -> setOf(ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS)
        project === hidden -> setOf(ProjectFrameCapability.HIDDEN_FRAME_GUEST)
        else -> emptySet()
      }

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }), disposable)
    // the frame shows the editors of the hidden guest, and "Current File" started a process in it
    activate(hidden)
    showRunningProcess(hidden, "hidden.txt")
    val stop = stopAction()

    assertThat(FrameRunConfigurations.runProjectsOf(owner)).describedAs("the selector lists no hidden guest").containsExactly(guest)
    for (place in GLOBAL_PLACES) {
      assertThat(StopAction.getProjectsToStopIn(eventOf(stop, owner, place))).describedAs("at the place '$place'").containsExactly(guest, hidden)
      val presentation = update(stop, eventOf(stop, owner, place))
      assertThat(presentation.isEnabledAndVisible).describedAs("at the place '$place'").isTrue()
      assertThat(presentation.text).describedAs("at the place '$place'").contains("hidden.txt")
    }

    // the one run project and the hidden guest are not several projects for the user
    showRunningProcess(guest, "guest-app")
    val chooserRows = readStopPopup(stop, eventOf(stop, owner, ActionPlaces.MAIN_MENU), ::chooserRowsOf)
    assertThat(chooserRows.dropLast(1)).describedAs("no row names a project").containsExactly("guest-app", "hidden.txt")
    val rows = readStopPopup(stop, toolbarEventOf(stop, owner), ::toolbarRowsOf)
    assertThat(rows.map { it.projectName }).describedAs("no row shows a project").containsExactly(null, null, null)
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

    val stop = stopAction()
    val event = eventOf(stop, owner)
    withContext(Dispatchers.EDT) { stop.update(event) }

    assertThat(event.presentation.isEnabled).describedAs("the guest has a process, and the owner has none").isTrue()
    assertThat(event.presentation.text).contains("guest-app")
  }

  @Test
  fun `Stop covers the processes of all run projects of the frame`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    addConfiguration(owner, "owner-app", select = true)
    activate(owner)
    val firstProcess = showRunningProcess(first, "first-app")
    val secondProcess = showRunningProcess(second, "second-app")
    val stop = stopAction()

    for (place in GLOBAL_PLACES) {
      val presentation = update(stop, eventOf(stop, owner, place))
      assertThat(presentation.isEnabledAndVisible).describedAs("at the place '$place'").isTrue()
      assertThat(presentation.text).describedAs("each of two run projects has one process, at the place '$place'").endsWith("...")
    }
    val chooserRows = readStopPopup(stop, eventOf(stop, owner, ActionPlaces.MAIN_MENU), ::chooserRowsOf)
    assertThat(chooserRows.dropLast(1)).describedAs("a row names its project").containsExactly("first-app (first)", "second-app (second)")
    assertThat(chooserRows.last()).startsWith("Stop All")

    val rows = readStopPopup(stop, toolbarEventOf(stop, owner), ::toolbarRowsOf)
    assertThat(rows.map { it.projectName }).describedAs("a row shows its project").containsExactly("first", "second", null)
    assertThat(rows[0].text).contains("first-app")
    assertThat(rows[1].text).contains("second-app")
    assertThat(rows[2].text).describedAs("the row Stop All has the count of the listed processes").contains("Stop All").contains(">2<")

    val stopAll = rows[2].action
    withContext(Dispatchers.EDT) { stopAll.actionPerformed(eventOf(stopAll, owner)) }

    awaitTermination(firstProcess, secondProcess)
    assertThat(update(stop, toolbarEventOf(stop, owner)).isVisible).describedAs("the frame has no process").isFalse()
  }

  @Test
  fun `the Stop chooser names the project of a process when two run projects run the same configuration name`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    activate(owner)
    showRunningProcess(first, "build")
    showRunningProcess(second, "build")
    val stop = stopAction()

    for (place in listOf(ActionPlaces.MAIN_MENU, ActionPlaces.KEYBOARD_SHORTCUT)) {
      val chooserRows = readStopPopup(stop, eventOf(stop, owner, place), ::chooserRowsOf)
      assertThat(chooserRows.dropLast(1)).describedAs("at the place '$place'").containsExactly("build (first)", "build (second)")
    }
  }

  @Test
  fun `Stop stops the one process of a run project that is not the current run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app", select = false)
    addConfiguration(guest, "guest-app", select = true)
    select(ownerApp)
    activate(owner)
    val guestProcess = showRunningProcess(guest, "guest-app")
    assertThat(FrameRunConfigurations.currentRunProjectOf(guest)).isSameAs(owner)
    val stop = stopAction()

    for (place in GLOBAL_PLACES) {
      val presentation = update(stop, eventOf(stop, owner, place))
      assertThat(presentation.isEnabledAndVisible).describedAs("at the place '$place'").isTrue()
      assertThat(presentation.text).describedAs("at the place '$place'").contains("guest-app")
    }
    withContext(Dispatchers.EDT) { stop.actionPerformed(eventOf(stop, owner, ActionPlaces.KEYBOARD_SHORTCUT)) }

    awaitTermination(guestProcess)
  }

  @Test
  fun `Stop with a run content descriptor stops only in the project of the event`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerProcess = showRunningProcess(owner, "owner-app")
    val guestProcess = showRunningProcess(guest, "guest-app")
    val stop = stopAction()
    // a run tool window gives its descriptor
    val inRunToolWindow = eventOf(stop, owner, descriptor = ownerProcess)

    assertThat(update(stop, inRunToolWindow).text).describedAs("the process of the guest does not count").contains("owner-app")
    withContext(Dispatchers.EDT) { stop.actionPerformed(inRunToolWindow) }

    awaitTermination(ownerProcess)
    assertThat(isStopRequested(guestProcess)).describedAs("the process of the guest").isFalse()
  }

  @Test
  fun `Stop of a frame with one project covers the processes of that project only`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    val other = openOwner("other")
    val otherProcess = showRunningProcess(other, "other-app")
    val stop = stopAction()
    assertThat(StopAction.getProjectsToStopIn(eventOf(stop, alone))).containsExactly(alone)
    assertThat(update(stop, eventOf(stop, alone)).isEnabled).describedAs("the process belongs to another frame").isFalse()
    assertThat(update(stop, toolbarEventOf(stop, alone)).isVisible).isFalse()

    val app = showRunningProcess(alone, "alone-app")
    assertThat(update(stop, eventOf(stop, alone)).text).contains("alone-app")

    val test = showRunningProcess(alone, "alone-test")
    assertThat(update(stop, eventOf(stop, alone)).text).endsWith("...")
    val rows = readStopPopup(stop, toolbarEventOf(stop, alone), ::toolbarRowsOf)
    assertThat(rows.map { it.projectName }).describedAs("a popup for one project shows no project").containsOnlyNulls().hasSize(3)
    val stopAll = rows.last().action
    withContext(Dispatchers.EDT) { stopAll.actionPerformed(eventOf(stopAll, alone)) }

    awaitTermination(app, test)
    assertThat(isStopRequested(otherProcess)).describedAs("the process of another frame").isFalse()
  }

  private fun stopAction(): AnAction = ActionManager.getInstance().getAction(IdeActions.ACTION_STOP_PROGRAM)

  /** Updates [action] for [event], and gives the presentation of the event. */
  private suspend fun update(action: AnAction, event: AnActionEvent): Presentation {
    withContext(Dispatchers.EDT) { action.update(event) }
    return event.presentation
  }

  /** An event of [action] at the Run widget of the frame of [project]. The event has a component, as a click on a toolbar button. */
  private suspend fun toolbarEventOf(action: AnAction, project: Project): AnActionEvent {
    val click = withContext(Dispatchers.UI) { MouseEvent(JPanel(), MouseEvent.MOUSE_CLICKED, 0L, 0, 0, 0, 1, false) }
    return eventOf(action, project, ActionPlaces.NEW_UI_RUN_TOOLBAR, inputEvent = click)
  }

  /** Performs [stop] with [event], and gives what [read] takes from the popup that the action opens. The popup does not show. */
  private suspend fun <T> readStopPopup(stop: AnAction, event: AnActionEvent, read: (JBPopup) -> T): T = withContext(Dispatchers.EDT) {
    val popups = ArrayList<JBPopup>()
    UiInterceptors.registerPossible(disposable, object : UiInterceptors.UiInterceptor<JBPopup>(JBPopup::class.java) {
      override fun doIntercept(component: JBPopup) {
        popups.add(component)
      }
    })
    stop.actionPerformed(event)
    val popup = checkNotNull(popups.singleOrNull()) { "Stop opened no popup" }
    try {
      read(popup)
    }
    finally {
      popup.cancel()
    }
  }

  private class StopRow(val text: String, val projectName: String?, val action: AnAction)

  /** The rows of the stop popup of the Run widget. */
  private fun toolbarRowsOf(popup: JBPopup): List<StopRow> {
    return (popup as ListPopup).listStep.values.map { it as PopupFactoryImpl.ActionItem }
      .map { StopRow(it.text, it.getClientProperty(ActionUtil.SECONDARY_TEXT), it.action) }
  }

  /** The texts of the rows of the classic stop chooser. */
  private fun chooserRowsOf(popup: JBPopup): List<String> {
    val model = checkNotNull(UIUtil.findComponentOfType(popup.content, JList::class.java)) { "The chooser has no list" }.model
    return List(model.size) { model.getElementAt(it).toString() }
  }

  /** Waits until the process of each of [descriptors] terminates. A stop terminates a process in the background. */
  private suspend fun awaitTermination(vararg descriptors: RunContentDescriptor) {
    withContext(Dispatchers.IO) {
      for (descriptor in descriptors) {
        assertThat(checkNotNull(descriptor.processHandler).waitFor(TERMINATION_TIMEOUT_MS))
          .describedAs("the process '${descriptor.displayName}' terminates")
          .isTrue()
      }
    }
  }

  private fun isStopRequested(descriptor: RunContentDescriptor): Boolean {
    return checkNotNull(descriptor.processHandler).getUserData(ProcessHandler.TERMINATION_REQUESTED) == true
  }

  private suspend fun select(configuration: RunnerAndConfigurationSettings) {
    val action = RunConfigurationsComboBoxAction.SelectConfigAction(configuration.configuration.project, configuration)
    withContext(Dispatchers.EDT) { action.actionPerformed(eventOf(action, configuration.configuration.project)) }
  }

  /**
   * Shows a running process with [name] in the Run tool window of [project], and gives its descriptor.
   * The test adds the content, because the run content manager shows no content in the unit test mode.
   */
  private suspend fun showRunningProcess(project: Project, name: String): RunContentDescriptor {
    // a process terminates only after its start
    val descriptor = descriptorOf(name, FakeProcessHandler(false).also { it.startNotify() })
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
    return descriptor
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

  /** Opens a new file with [name] in an editor of [project], when the project can run its current file. */
  private suspend fun openInEditor(project: Project, name: String) {
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
    // the Run action computes no current file before the post-startup activities
    while (!StartupManager.getInstance(project).postStartupActivityPassed()) {
      delay(10)
    }
    val file = withContext(Dispatchers.IO) {
      val path = Path.of(checkNotNull(project.basePath)).resolve(name)
      path.writeText("content of $name")
      checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { "Can't find $path" }
    }
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(file, false) }
  }

  private fun activate(project: Project) {
    WindowManagerEx.getInstanceEx().setActiveProject(project)
  }

  private fun eventOf(
    action: AnAction,
    project: Project,
    place: String = ActionPlaces.MAIN_MENU,
    descriptor: RunContentDescriptor? = null,
    inputEvent: InputEvent? = null,
  ): AnActionEvent {
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(ExecutionDataKeys.RUN_CONTENT_DESCRIPTOR, descriptor)
      .build()
    return AnActionEvent.createEvent(action, context, null, place, ActionUiKind.NONE, inputEvent)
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

/** Makes each file runnable: its configuration has the name of the file. */
private class FileNameProducer : LazyRunConfigurationProducer<FakeRunConfiguration>() {
  override fun getConfigurationFactory(): ConfigurationFactory = FakeConfigurationFactory.INSTANCE

  override fun setupConfigurationFromContext(
    configuration: FakeRunConfiguration,
    context: ConfigurationContext,
    sourceElement: Ref<PsiElement>,
  ): Boolean {
    val file = context.psiLocation?.containingFile ?: return false
    configuration.name = file.name
    sourceElement.set(file)
    return true
  }

  override fun isConfigurationFromContext(configuration: FakeRunConfiguration, context: ConfigurationContext): Boolean = false
}
