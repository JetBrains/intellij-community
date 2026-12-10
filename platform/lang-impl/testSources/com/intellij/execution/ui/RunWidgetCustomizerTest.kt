// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.EditConfigurationsDialogCustomizer
import com.intellij.execution.impl.FakeConfigurationFactory
import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import javax.swing.Action
import kotlin.io.path.createDirectories

/**
 * The run widget with an [EditConfigurationsDialogCustomizer].
 *
 * When [EditConfigurationsDialogCustomizer.getNewConfigurationFactory] gives a factory,
 * the run widget of a frame without run configurations shows only the Run button for a new configuration.
 * When [EditConfigurationsDialogCustomizer.isRunOnly] is `true`, the run widget has no Debug button, and the IDE has no Debug popup.
 * When [EditConfigurationsDialogCustomizer.hasRunWidgetMoreButton] is `false`, the run widget has no More button.
 */
@TestApplication
internal class RunWidgetCustomizerTest {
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
  fun `without run configurations, the run widget shows only the Run button for a new configuration`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    createNewConfigurationsWith(FakeConfigurationFactory.INSTANCE)

    val widget = widgetOf(guest)

    assertThat(widget.executorActionIds).containsExactly(RUN_NEW_CONFIGURATION)
    assertThat(widget.isNewConfigurationVisible).describedAs("the Run button for a new configuration").isTrue()
    assertThat(widget.isSelectorVisible).describedAs("the configuration selector").isFalse()
    assertThat(widget.isMoreVisible).describedAs("the More button").isFalse()
  }

  @Test
  fun `a configuration in one run project of the frame keeps the selector and the executors`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    createNewConfigurationsWith(FakeConfigurationFactory.INSTANCE)
    RunManager.getInstance(owner).let { it.addConfiguration(it.createConfiguration("owner-app", FakeConfigurationFactory.INSTANCE)) }

    val widget = widgetOf(guest)

    assertThat(widget.executorActionIds).contains(IdeActions.ACTION_DEFAULT_RUNNER).doesNotContain(RUN_NEW_CONFIGURATION)
    assertThat(widget.isNewConfigurationVisible).describedAs("the Run button for a new configuration").isFalse()
    assertThat(widget.isSelectorVisible).describedAs("the configuration selector").isTrue()
    assertThat(widget.isMoreVisible).describedAs("the More button").isTrue()
  }

  @Test
  fun `a customizer without the More button hides the More button of a selected configuration`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    selectConfiguration(project)
    maskCustomizer(object : TestCustomizer() {
      override fun hasRunWidgetMoreButton(): Boolean = false
    })

    val widget = widgetOf(project)

    assertThat(widget.isSelectorVisible).describedAs("the configuration selector").isTrue()
    assertThat(widget.isMoreVisible).describedAs("the More button").isFalse()
  }

  @Test
  fun `without the factory of a customizer, the run widget of a frame without run configurations keeps the selector`(): Unit =
    timeoutRunBlocking {
      val alone = openOwner("alone")
      ExtensionTestUtil.maskExtensions(CUSTOMIZER_EP_NAME, emptyList(), disposable)

      val widget = widgetOf(alone)

      assertThat(widget.executorActionIds).contains(IdeActions.ACTION_DEFAULT_RUNNER).doesNotContain(RUN_NEW_CONFIGURATION)
      assertThat(widget.isNewConfigurationVisible).describedAs("the Run button for a new configuration").isFalse()
      assertThat(widget.isSelectorVisible).describedAs("the configuration selector").isTrue()
    }

  @Test
  fun `with a run-only customizer, the run widget has no Debug button for a configuration of any type`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    selectConfiguration(project)
    makeRunOnly()

    val widget = widgetOf(project)

    assertThat(widget.executorActionIds).contains(IdeActions.ACTION_DEFAULT_RUNNER, IdeActions.ACTION_DEFAULT_DEBUGGER)
    assertThat(isVisible(action(IdeActions.ACTION_DEFAULT_RUNNER), project)).describedAs("the Run button").isTrue()
    assertThat(isVisible(action(IdeActions.ACTION_DEFAULT_DEBUGGER), project)).describedAs("the Debug button").isFalse()
  }

  @Test
  fun `with a run-only customizer, the run widget has no Debug button when no configuration is selected`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    selectConfiguration(project)
    RunManager.getInstance(project).selectedConfiguration = null
    makeRunOnly()

    assertThat(isVisible(action(IdeActions.ACTION_DEFAULT_DEBUGGER), project)).describedAs("the Debug button").isFalse()
  }

  @Test
  fun `without a run-only customizer, the run widget keeps the Debug button`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    selectConfiguration(project)
    ExtensionTestUtil.maskExtensions(CUSTOMIZER_EP_NAME, emptyList(), disposable)

    assertThat(isVisible(action(IdeActions.ACTION_DEFAULT_DEBUGGER), project)).describedAs("the Debug button").isTrue()
  }

  @Test
  fun `with a run-only customizer, the IDE has no Debug popup and keeps the Run popup`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    makeRunOnly()

    assertThat(isVisible(action(CHOOSE_RUN_CONFIGURATION), project)).describedAs("the Run popup").isTrue()
    assertThat(isVisible(action(CHOOSE_DEBUG_CONFIGURATION), project)).describedAs("the Debug popup").isFalse()
  }

  @Test
  fun `without a run-only customizer, the IDE keeps the Debug popup`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    ExtensionTestUtil.maskExtensions(CUSTOMIZER_EP_NAME, emptyList(), disposable)

    assertThat(isVisible(action(CHOOSE_DEBUG_CONFIGURATION), project)).describedAs("the Debug popup").isTrue()
  }

  @Test
  fun `a run-only customizer hides only the executors other than Run`() {
    val run = checkNotNull(ExecutorRegistry.getInstance().getExecutorById(DefaultRunExecutor.EXECUTOR_ID))
    val debug = checkNotNull(ExecutorRegistry.getInstance().getExecutorById(ToolWindowId.DEBUG))
    makeRunOnly()

    assertThat(EditConfigurationsDialogCustomizer.hidesExecutor(run)).describedAs("Run").isFalse()
    assertThat(EditConfigurationsDialogCustomizer.hidesExecutor(debug)).describedAs("Debug").isTrue()
  }

  /** Makes the customizer of the dialog give [factory] for the configuration that the run widget creates. */
  private fun createNewConfigurationsWith(factory: ConfigurationFactory) {
    maskCustomizer(object : TestCustomizer() {
      override fun getNewConfigurationFactory(): ConfigurationFactory = factory
    })
  }

  /** Makes the customizer of the dialog start a configuration only with the Run executor. */
  private fun makeRunOnly() {
    maskCustomizer(object : TestCustomizer() {
      override fun isRunOnly(): Boolean = true
    })
  }

  private fun maskCustomizer(customizer: EditConfigurationsDialogCustomizer) {
    ExtensionTestUtil.maskExtensions(CUSTOMIZER_EP_NAME, listOf(customizer), disposable)
  }

  /** Adds a configuration to [project] and selects it. */
  private fun selectConfiguration(project: Project) {
    val runManager = RunManager.getInstance(project)
    val settings = runManager.createConfiguration("app", FakeConfigurationFactory.INSTANCE)
    runManager.addConfiguration(settings)
    runManager.selectedConfiguration = settings
  }

  private fun action(id: String): AnAction = checkNotNull(ActionManager.getInstance().getAction(id)) { "No action $id" }

  /** Updates the actions of the run widget of [project] as the toolbar of the widget does. */
  private fun widgetOf(project: Project): RunWidgetState {
    val actionManager = ActionManager.getInstance()
    val executors = actionManager.getAction("RunToolbarTopLevelExecutorActionGroup") as ActionGroup
    return RunWidgetState(
      executorActionIds = executors.getChildren(eventOf(executors, project)).map { actionManager.getId(it) },
      isNewConfigurationVisible = isVisible(actionManager.getAction(RUN_NEW_CONFIGURATION), project),
      isSelectorVisible = isVisible(actionManager.getAction("RedesignedRunConfigurationSelector"), project),
      isMoreVisible = isVisible(actionManager.getAction("MoreRunToolbarActions"), project),
    )
  }

  private fun isVisible(action: AnAction, project: Project): Boolean {
    val event = eventOf(action, project)
    action.update(event)
    return event.presentation.isVisible
  }

  private fun eventOf(action: AnAction, project: Project): AnActionEvent {
    val context = SimpleDataContext.getProjectContext(project)
    return AnActionEvent.createEvent(action, context, null, ActionPlaces.NEW_UI_RUN_TOOLBAR, ActionUiKind.TOOLBAR, null)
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

  /** Opens the project at [path], and waits until its run manager reads the configurations. */
  private suspend fun open(path: Path, options: OpenProjectTask): Project {
    val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
    while (RunManager.IS_RUN_MANAGER_INITIALIZED.get(project) != true) {
      delay(10)
    }
    return project
  }

  private suspend fun directory(name: String): Path = withContext(Dispatchers.IO) {
    directoryFixture.get().resolve(name).createDirectories()
  }
}

private abstract class TestCustomizer : EditConfigurationsDialogCustomizer {
  override fun getTitle(): String = "Run Configuration"

  override fun createNewConfigurationActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action> = actions
}

/** The ids of the executor actions of the run widget, and the visibility of its other buttons. */
private data class RunWidgetState(
  val executorActionIds: List<String?>,
  val isNewConfigurationVisible: Boolean,
  val isSelectorVisible: Boolean,
  val isMoreVisible: Boolean,
)

private const val RUN_NEW_CONFIGURATION = "RunNewConfiguration"
private const val CHOOSE_RUN_CONFIGURATION = "ChooseRunConfiguration"
private const val CHOOSE_DEBUG_CONFIGURATION = "ChooseDebugConfiguration"

private val CUSTOMIZER_EP_NAME: ExtensionPointName<EditConfigurationsDialogCustomizer> =
  ExtensionPointName("com.intellij.execution.editConfigurationsDialogCustomizer")
