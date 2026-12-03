// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.notification.Notification
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.module.ConfigurationErrorDescription
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.project.stateStore
import com.intellij.testFramework.TemporaryDirectoryExtension
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.createOrLoadProject
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.loadProjectAndCheckResults
import com.intellij.util.io.assertMatches
import com.intellij.util.io.directoryContentOf
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Path
import java.nio.file.Paths


@TestApplication
class LoadInvalidProjectTest {
  companion object {
    private val testDataRoot: Path
      get() = Paths.get(PathManagerEx.getCommunityHomePath()).resolve("platform/platform-tests/testData/configurationStore/invalid")

    private fun getProjectLoadingErrorNotification(project: Project): List<Notification> {
      return NotificationsManager.getNotificationsManager()
        .getNotificationsOfType(Notification::class.java, project)
        .filter { it.groupId == "Project Loading Error" }
    }

    private fun checkProjectHasProjectLoadingErrorNotification(project: Project) {
      val notifications = getProjectLoadingErrorNotification(project)
      assertThat(notifications).hasSize(1)
      assertThat(notifications.single().content)
        .startsWith("Configuration files aren't loaded for projects opened in the safe mode.")
    }

    fun checkProjectHasNotProjectLoadingErrorNotifications(project: Project) {
      val notifications = getProjectLoadingErrorNotification(project)
      assertThat(notifications).isEmpty()
    }
  }

  @JvmField
  @RegisterExtension
  val tempDirectory = TemporaryDirectoryExtension()

  @TestDisposable
  lateinit var disposable: Disposable
  private val errors = ArrayList<ConfigurationErrorDescription>()

  @BeforeEach
  fun setUp() {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(disposable, errors::add)
  }

  @Test
  fun `load empty iml`(): Unit = runBlocking {
    loadProjectAndCheckResults("empty-iml-file") { project ->
      assertContainsSingleModuleFoo(project)
      assertThat(errors.single().description).contains("foo.iml")
    }
  }

  @Test
  fun `malformed xml in iml`(): Unit = runBlocking {
    loadProjectAndCheckResults("malformed-xml-in-iml") { project ->
      assertContainsSingleModuleFoo(project)
      assertThat(errors.single().description).contains("foo.iml")
    }
  }

  @Test
  fun `unknown classpath provider in iml`(): Unit = runBlocking {
    loadProjectAndCheckResults("unknown-classpath-provider-in-iml") { project ->
      assertContainsSingleModuleFoo(project)
      assertThat(errors.single().description).contains("foo.iml")
    }
  }

  @Test
  fun `no iml file`(): Unit = runBlocking {
    loadProjectAndCheckResults("no-iml-file") { project ->
      //this repeats behavior in the old model: if iml files doesn't exist we create a module with empty configuration and report no errors
      assertThat(ModuleManager.getInstance(project).modules.single().name).isEqualTo("foo")
      assertThat(errors).isEmpty()
    }
  }

  @Test
  fun `missing library tag in module library dependency`(): Unit = runBlocking {
    loadProjectAndCheckResults("missing-module-library-tag-in-iml") { project ->
      assertContainsSingleModuleFoo(project)
      assertThat(errors.single().description).contains("foo.iml")
    }
  }

  private fun assertContainsSingleModuleFoo(project: Project) {
    assertThat(ModuleManager.getInstance(project).modules).hasSize(1)
    assertThat(WorkspaceModel.getInstance(project).currentSnapshot.entities(ModuleEntity::class.java).single().name).isEqualTo("foo")
  }

  @Test
  fun `empty library xml`(): Unit = runBlocking {
    loadProjectAndCheckResults("empty-library-xml") { project ->
      //this repeats behavior in the old model: if library configuration file cannot be parsed it's silently ignored
      assertThat(LibraryTablesRegistrar.getInstance().getLibraryTable(project).libraries).isEmpty()
      assertThat(errors).isEmpty()
    }
  }

  @Test
  fun `duplicating libraries`(): Unit = runBlocking {
    loadProjectAndCheckResults("duplicating-libraries") { project ->
      assertThat(LibraryTablesRegistrar.getInstance().getLibraryTable(project).libraries.single().name).isEqualTo("foo")
      assertThat(errors).isEmpty()

      project.stateStore.save()
      val expected = directoryContentOf(testDataRoot.resolve("duplicating-libraries-fixed"))
          .mergeWith(directoryContentOf(testDataRoot.resolve ("common")))
      val projectDir = project.stateStore.directoryStorePath!!.parent
      projectDir.assertMatches(expected)
    }
  }

  private fun loadUntrustedProjectCheckResults(
    projectTemplate: Path,
    task: suspend (Project) -> Unit,
  ) {
    fun createUntrustedProject(targetDir: VirtualFile): Path {
      val projectDir = VfsUtil.virtualToIoFile(targetDir)
      FileUtil.copyDir(projectTemplate.toFile(), projectDir)
      VfsUtil.markDirtyAndRefresh(false, true, true, targetDir)
      val projectDirPath = projectDir.toPath()
      TrustedProjects.setProjectTrusted(projectDirPath, false)
      return projectDirPath
    }
    TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled {
      runBlocking {
        createOrLoadProject(tempDirectory, ::createUntrustedProject, loadComponentState = true, useDefaultProjectSettings = false, task = task)
      }
    }
  }

  private suspend fun checkUntrustedModuleIsNotLoaded(project: Project, moduleName: String) {
    val moduleEntities = WorkspaceModel.getInstance(project).currentSnapshot.entities(ModuleEntity::class.java)

    assertThat(moduleEntities.find { module -> module.name == moduleName }).isNull()
  }

  @Test
  fun `remote iml paths must not be loaded in untrusted projects`() {
    IoTestUtil.assumeWindows()
    loadUntrustedProjectCheckResults(testDataRoot.resolve("remote-iml-path")) { project ->
      checkProjectHasProjectLoadingErrorNotification(project)
      checkUntrustedModuleIsNotLoaded(project, "foo") // 'foo' is not a random name, but a concrete module name from test data
    }
  }

  @Test
  fun `remote iml paths must not be loaded in untrusted projects (with protocol)`() {
    loadUntrustedProjectCheckResults(testDataRoot.resolve("remote-iml-path-with-protocol")) { project ->
      checkProjectHasProjectLoadingErrorNotification(project)
      checkUntrustedModuleIsNotLoaded(project, "foo") // 'foo' is not a random name, but a concrete module name from test data
    }
  }

  @Test
  fun `remote roots must not be loaded in untrusted projects`() {
    IoTestUtil.assumeWindows()
    loadUntrustedProjectCheckResults(testDataRoot.resolve("remote-roots")) { project ->
      checkProjectHasProjectLoadingErrorNotification(project)
      checkUntrustedModuleIsNotLoaded(project, "foo") // 'foo' is not a random name, but a concrete module name from test data
    }
  }

  @Test
  fun `remote roots must not be loaded in untrusted projects (with protocol)`() {
    loadUntrustedProjectCheckResults(testDataRoot.resolve("remote-roots-with-protocol")) { project ->
      checkProjectHasProjectLoadingErrorNotification(project)
      checkUntrustedModuleIsNotLoaded(project, "foo") // 'foo' is not a random name, but a concrete module name from test data
    }
  }

  private suspend fun loadProjectAndCheckResults(testDataDirName: String, checkProject: suspend (Project) -> Unit) {
    return loadProjectAndCheckResults(projectPaths = listOf(testDataRoot.resolve("common"), testDataRoot.resolve(testDataDirName)),
                                      tempDirectory = tempDirectory,
                                      checkProject = checkProject)
  }
}
