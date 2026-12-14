// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.runners

import com.intellij.concurrency.installThreadContext
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.ExecutionManagerImpl
import com.intellij.execution.impl.FakeConfigurationFactory
import com.intellij.execution.impl.FakeProgramRunner
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.concurrency.createChildContextIgnoreStructuredConcurrency
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.concurrency.await
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.createDirectories

/**
 * The data context of an [ExecutionEnvironment] gives the project of the environment and the base directory of that project,
 * when the context that starts the environment comes from another project.
 * A context without a project stays as it is.
 * When the start ends, the context keeps only the project, the project directory, the module and the file.
 */
@TestApplication
internal class ExecutionEnvironmentDataContextTest {
  private val directoryFixture = tempPathFixture()

  @AfterEach
  fun closeProjects() {
    for (project in ProjectManager.getInstance().openProjects) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  @Test
  fun `the data context has the project of the environment when the context comes from another project`(): Unit = timeoutRunBlocking {
    val other = openProject("other")
    val project = openProject("project")
    val directory = baseDirectoryOf(project)

    val context = environmentContext(project) { SimpleDataContext.getProjectContext(other) }

    assertThat(CommonDataKeys.PROJECT.getData(context)).isSameAs(project)
    assertThat(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY.getData(context)).isEqualTo(directory).isNotEqualTo(baseDirectoryOf(other))
  }

  @Test
  fun `a project directory that the context holds does not win over the project of the environment`(): Unit = timeoutRunBlocking {
    val other = openProject("other")
    val otherDirectory = baseDirectoryOf(other)
    val project = openProject("project")
    val directory = baseDirectoryOf(project)

    val context = environmentContext(project) {
      SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, other)
        .add(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY, otherDirectory)
        .build()
    }

    assertThat(CommonDataKeys.PROJECT.getData(context)).isSameAs(project)
    assertThat(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY.getData(context)).isEqualTo(directory).isNotEqualTo(otherDirectory)
  }

  @Test
  fun `a context without a project stays without a project`(): Unit = timeoutRunBlocking {
    val project = openProject("project")

    val context = environmentContext(project) { DataContext.EMPTY_CONTEXT }

    assertThat(CommonDataKeys.PROJECT.getData(context)).isNull()
    assertThat(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY.getData(context)).isNull()
  }

  @Test
  fun `a context of the same project keeps its own project directory`(): Unit = timeoutRunBlocking {
    val project = openProject("project")
    val elsewhere = virtualDirectory(directory("elsewhere"))

    val context = environmentContext(project) {
      SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, project)
        .add(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY, elsewhere)
        .build()
    }

    assertThat(CommonDataKeys.PROJECT.getData(context)).isSameAs(project)
    assertThat(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY.getData(context)).isEqualTo(elsewhere).isNotEqualTo(baseDirectoryOf(project))
  }

  @Test
  fun `the released context keeps the project and the file`(): Unit = timeoutRunBlocking {
    val project = openProject("project")
    val file = virtualDirectory(directory("file"))
    val environment = environment(project) {
      SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, project)
        .add(CommonDataKeys.VIRTUAL_FILE, file)
        .add(UI_KEY, "editor")
        .build()
    }
    assertThat(UI_KEY.getData(checkNotNull(environment.dataContext))).isEqualTo("editor")

    environment.releaseDataContext().await()

    val context = checkNotNull(environment.dataContext) { "The environment has no data context after the release" }
    assertThat(CommonDataKeys.PROJECT.getData(context)).isSameAs(project)
    assertThat(CommonDataKeys.VIRTUAL_FILE.getData(context)).isEqualTo(file)
    assertThat(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY.getData(context)).isEqualTo(baseDirectoryOf(project))
    assertThat(UI_KEY.getData(context)).isNull()
  }

  @Test
  fun `a new start replaces the released context`(): Unit = timeoutRunBlocking {
    val project = openProject("project")
    val environment = environment(project) { SimpleDataContext.getProjectContext(project) }
    environment.releaseDataContext().await()

    withContext(Dispatchers.EDT) {
      environment.setDataContext(SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(UI_KEY, "editor").build())
    }

    assertThat(UI_KEY.getData(checkNotNull(environment.dataContext))).isEqualTo("editor")
  }

  @Test
  fun `the thread context of a child of the start holds no data context after the release`(): Unit = timeoutRunBlocking {
    val project = openProject("project")
    val environment = environment(project) { startContext(project) }

    // A UI component that the start creates keeps a child context of the start, as UiNotifyConnector does.
    val childContext = ExecutionManagerImpl.withEnvironmentDataContext(environment) {
      createChildContextIgnoreStructuredConcurrency("test").context
    }
    assertThat(UI_KEY.getData(checkNotNull(startDataContextOf(childContext)))).isEqualTo("editor")

    ExecutionManagerImpl.releaseEnvironmentDataContext(environment).await()

    assertThat(startDataContextOf(childContext)).isNull()
  }

  @Test
  fun `a nested scope of the same data context adds no element that survives the release`(): Unit = timeoutRunBlocking {
    val project = openProject("project")
    val environment = environment(project) { startContext(project) }

    // A runner installs the context of the environment again, inside the start. See PythonRunner.
    val childContext = ExecutionManagerImpl.withEnvironmentDataContext(environment) {
      ExecutionManagerImpl.withEnvironmentDataContext(environment.dataContext) {
        createChildContextIgnoreStructuredConcurrency("test").context
      }
    }
    assertThat(UI_KEY.getData(checkNotNull(startDataContextOf(childContext)))).isEqualTo("editor")

    ExecutionManagerImpl.releaseEnvironmentDataContext(environment).await()

    assertThat(startDataContextOf(childContext)).isNull()
  }

  @Test
  fun `the disposal drops the context`(): Unit = timeoutRunBlocking {
    val project = openProject("project")
    val environment = environment(project) { SimpleDataContext.getProjectContext(project) }

    environment.dispose()

    assertThat(environment.dataContext).isNull()
  }

  /**
   * The data context of an environment of [project] that starts from the result of [context].
   * The helper makes the two contexts on the EDT, as the start of a configuration does.
   * The test reads the result off the EDT, as a before-launch task does.
   */
  private suspend fun environmentContext(project: Project, context: () -> DataContext): DataContext {
    return checkNotNull(environment(project, context).dataContext) { "The environment has no data context" }
  }

  /** A data context of a start of [project] that also holds the UI data of the start. */
  private fun startContext(project: Project): DataContext {
    return SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(UI_KEY, "editor").build()
  }

  /** The data context of the start that [context] carries, as a child computation of the start reads it. */
  private fun startDataContextOf(context: CoroutineContext): DataContext? {
    return installThreadContext(context, true).use { ExecutionManagerImpl.getEnvironmentDataContext() }
  }

  /** An environment of [project] that starts from the result of [context]. The helper makes both on the EDT. */
  private suspend fun environment(project: Project, context: () -> DataContext): ExecutionEnvironment = withContext(Dispatchers.EDT) {
    val settings = RunManager.getInstance(project).createConfiguration("app", FakeConfigurationFactory.INSTANCE)
    ExecutionEnvironmentBuilder(project, DefaultRunExecutor.getRunExecutorInstance())
      .runnerAndSettings(FakeProgramRunner.INSTANCE, settings)
      .dataContext(context())
      .build()
  }

  /** The base directory of [project] in the VFS. The refresh makes sure that the environment finds the directory too. */
  private suspend fun baseDirectoryOf(project: Project): VirtualFile = virtualDirectory(Path.of(checkNotNull(project.basePath)))

  private suspend fun virtualDirectory(path: Path): VirtualFile = withContext(Dispatchers.IO) {
    checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { "No directory at $path in the VFS" }
  }

  private suspend fun openProject(name: String): Project {
    val path = directory(name)
    val options = OpenProjectTask(createTestOpenProjectOptions()) { isNewProject = true }
    return checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
  }

  private suspend fun directory(name: String): Path = withContext(Dispatchers.IO) {
    directoryFixture.get().resolve(name).createDirectories()
  }

  private companion object {
    /** A key that stands for the UI data of the start, such as an editor. */
    val UI_KEY: DataKey<String> = DataKey.create("ExecutionEnvironmentDataContextTest.ui")
  }
}
