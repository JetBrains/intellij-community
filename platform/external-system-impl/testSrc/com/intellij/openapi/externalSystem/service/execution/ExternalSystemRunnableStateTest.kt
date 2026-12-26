// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.build.BuildView
import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.FakeRerunAction
import com.intellij.execution.ui.ExecutionConsole
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.externalSystem.execution.ExternalSystemExecutionConsoleManager
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.service.project.ExternalSystemProjectResolver
import com.intellij.openapi.externalSystem.task.ExternalSystemTaskManager
import com.intellij.openapi.externalSystem.util.ExternalSystemConstants
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.observable.util.whenDisposed
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestUtil.TEST_EXTERNAL_SYSTEM_ID
import com.intellij.platform.externalSystem.testFramework.TestExternalSystemExecutionSettings
import com.intellij.platform.externalSystem.testFramework.TestExternalSystemManager
import com.intellij.platform.externalSystem.testFramework.fixtures.projectFixture
import com.intellij.platform.externalSystem.testFramework.fixtures.workspaceFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
internal class ExternalSystemRunnableStateTest {

  private val testDisposable by disposableFixture()
  private val projectRootFixture = tempPathFixture()
  private val projectRoot by projectRootFixture

  private val workspaceFixture = workspaceFixture()
  private val projectFixture = workspaceFixture.projectFixture(projectRootFixture)
  private val project by projectFixture

  @BeforeEach
  fun setUp() {
    TrustedProjects.setProjectTrusted(project, true)
    val registryValue = Registry.get(
      TEST_EXTERNAL_SYSTEM_ID.id + ExternalSystemConstants.USE_IN_PROCESS_COMMUNICATION_REGISTRY_KEY_SUFFIX
    )
    registryValue.setValue(true)
    testDisposable.whenDisposed { registryValue.resetToDefault() }

    ExternalSystemManager.EP_NAME.point.registerExtension(NoOpExternalSystemManager(project), testDisposable)
    ConfigurationType.CONFIGURATION_TYPE_EP.point.registerExtension(TestExternalSystemConfigurationType(), testDisposable)
  }

  @Test
  fun `test execution result restart actions exclude task rerun action and keep console restart actions`(): Unit = timeoutRunBlocking {
    val customRestartAction = TestRestartAction()
    val restartActionsCalls = AtomicInteger(0)
    val consoleManager = TestConsoleManager(
      restartActionsProvider = {
        restartActionsCalls.incrementAndGet()
        arrayOf(customRestartAction)
      },
    )

    val executionResult = executeTask(consoleManager)

    assertThat(executionResult.restartActions).containsExactly(customRestartAction)

    val buildView = executionResult.executionConsole as BuildView
    assertThat(buildView.restartActions).hasSize(2)
    assertThat(buildView.restartActions[0]).isInstanceOf(FakeRerunAction::class.java)
    assertThat(buildView.restartActions[1]).isSameAs(customRestartAction)
    assertEquals(1, restartActionsCalls.get())
  }

  @Test
  fun `test execution result restart actions are empty when console provides none`(): Unit = timeoutRunBlocking {
    val consoleManager = TestConsoleManager(restartActionsProvider = { AnAction.EMPTY_ARRAY })

    val executionResult = executeTask(consoleManager)

    assertThat(executionResult.restartActions).isEmpty()

    val buildView = executionResult.executionConsole as BuildView
    assertThat(buildView.restartActions).hasSize(1)
    assertThat(buildView.restartActions[0]).isInstanceOf(FakeRerunAction::class.java)
  }

  private suspend fun executeTask(consoleManager: TestConsoleManager): DefaultExecutionResult {
    ExternalSystemExecutionConsoleManager.EP_NAME.point.registerExtension(consoleManager, LoadingOrder.FIRST, testDisposable)

    val taskSettings = ExternalSystemTaskExecutionSettings().apply {
      externalSystemIdString = TEST_EXTERNAL_SYSTEM_ID.id
      externalProjectPath = projectRoot.toCanonicalPath()
      taskNames = listOf("test")
    }
    val environment = requireNotNull(
      ExternalSystemUtil.createExecutionEnvironment(
        project,
        TEST_EXTERNAL_SYSTEM_ID,
        taskSettings,
        DefaultRunExecutor.EXECUTOR_ID,
      )
    )
    val state = environment.state as ExternalSystemRunnableState

    val executionResult = withContext(Dispatchers.EDT) {
      state.execute(environment.executor, environment.runner) as DefaultExecutionResult
    }
    val terminated = withContext(Dispatchers.IO) {
      executionResult.processHandler.waitFor(5_000)
    }
    assertTrue(terminated, "External system process handler did not terminate in time")
    return executionResult
  }

  private class TestConsoleManager(
    private val restartActionsProvider: () -> Array<AnAction>,
  ) : AbstractExternalSystemExecutionConsoleManager() {

    override fun getExternalSystemId(): ProjectSystemId = TEST_EXTERNAL_SYSTEM_ID

    override fun getRestartActions(consoleView: ExecutionConsole): Array<AnAction> = restartActionsProvider()
  }

  private class TestRestartAction : AnAction("Custom Restart") {
    override fun actionPerformed(e: AnActionEvent) {}
  }

  private class TestExternalSystemConfigurationType : AbstractExternalSystemTaskConfigurationType(TEST_EXTERNAL_SYSTEM_ID) {
    override fun getConfigurationFactoryId(): String = "Test_external_system_id"
  }

  private class NoOpExternalSystemManager(project: Project) : TestExternalSystemManager(project) {
    override fun getProjectResolverClass(): Class<out ExternalSystemProjectResolver<TestExternalSystemExecutionSettings>> =
      NoOpExternalSystemProjectResolver::class.java

    override fun getTaskManagerClass(): Class<out ExternalSystemTaskManager<TestExternalSystemExecutionSettings>> =
      NoOpExternalSystemTaskManager::class.java
  }

  class NoOpExternalSystemProjectResolver : ExternalSystemProjectResolver<TestExternalSystemExecutionSettings> {
    override fun resolveProjectInfo(
      id: ExternalSystemTaskId,
      projectPath: String,
      isPreviewMode: Boolean,
      settings: TestExternalSystemExecutionSettings?,
      listener: ExternalSystemTaskNotificationListener,
    ): DataNode<ProjectData>? = null

    override fun cancelTask(taskId: ExternalSystemTaskId, listener: ExternalSystemTaskNotificationListener): Boolean = false
  }

  class NoOpExternalSystemTaskManager : ExternalSystemTaskManager<TestExternalSystemExecutionSettings> {
    override fun executeTasks(
      projectPath: String,
      id: ExternalSystemTaskId,
      settings: TestExternalSystemExecutionSettings,
      listener: ExternalSystemTaskNotificationListener,
    ) {
    }

    override fun cancelTask(id: ExternalSystemTaskId, listener: ExternalSystemTaskNotificationListener): Boolean = false
  }
}
