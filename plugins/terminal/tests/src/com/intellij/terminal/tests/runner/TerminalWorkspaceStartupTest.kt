// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.runner

import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil.setStartOptionsInTest
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.ProjectWorkspaceFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider
import org.jetbrains.plugins.terminal.runner.LocalOptionsConfigurer
import org.jetbrains.plugins.terminal.startup.TerminalWorkingDirectoryCustomizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting

/**
 * The start of a new tab in a workspace of several projects: the start directory and the context project. As in
 * JetBrains Focus, the host is not a project of the workspace.
 */
@TestApplication
internal class TerminalWorkspaceStartupTest {
  private val workspaceFixture = projectWorkspaceFixture("lib")
  private val tempDirectory: Path by tempPathFixture()

  @TestDisposable
  private lateinit var testDisposable: Disposable

  @Test
  fun `the project of the selected editor gives the contextual directory`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = workspaceFixture.get()
    val (hostDirectory, memberDirectory) = maskContextualDirectories(setup)

    selectFile(setup, setup.members[0], setup.createFile(setup.members[0], "Member.txt"))
    assertEquals(memberDirectory.toString(), findStartDirectoryOfNewTab(setup.hostProject))

    selectFile(setup, setup.hostProject, setup.createFile(setup.hostProject, "Host.txt"))
    assertEquals(hostDirectory.toString(), findStartDirectoryOfNewTab(setup.members[0]))
  }

  @Test
  fun `the primary project gives the contextual directory without a selected editor`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    val (_, memberDirectory) = maskContextualDirectories(setup)

    assertEquals(memberDirectory.toString(), findStartDirectoryOfNewTab(setup.hostProject))
  }

  @Test
  fun `the contextual directory of the primary project wins over the Start directory`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    val (_, memberDirectory) = maskContextualDirectories(setup)
    setStartOptionsInTest(setup.hostProject, createTmpDirectory("configured"), shellCommandLine = null, testDisposable)

    assertEquals(memberDirectory.toString(), findStartDirectoryOfNewTab(setup.hostProject))
  }

  @Test
  fun `a new tab starts in the folder of the primary project, not of the host`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()

    val actual = findStartDirectoryOfNewTab(setup.hostProject)

    assertEquals(Path.of(setup.members[0].basePath!!).toRealPath(), Path.of(actual!!).toRealPath())
  }

  @Test
  fun `a new tab of a workspace with no project starts in the user home`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    closeMember(setup)

    assertEquals(System.getProperty("user.home"), findStartDirectoryOfNewTab(setup.hostProject))
  }

  @Test
  fun `a configured Start directory wins when the projects of the workspace change`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    val configuredDirectory = createTmpDirectory("configured")
    setStartOptionsInTest(setup.hostProject, configuredDirectory, shellCommandLine = null, testDisposable)
    assertEquals(configuredDirectory.toString(), findStartDirectoryOfNewTab(setup.hostProject))

    closeMember(setup)

    assertEquals(configuredDirectory.toString(), findStartDirectoryOfNewTab(setup.hostProject))
  }

  @Test
  fun `a deleted Start directory gives the folder of the primary project`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    val deletedDirectory = createTmpDirectory("deleted")
    setStartOptionsInTest(setup.hostProject, deletedDirectory, shellCommandLine = null, testDisposable)
    deletedDirectory.deleteExisting()

    val actual = findStartDirectoryOfNewTab(setup.hostProject)

    assertEquals(Path.of(setup.members[0].basePath!!).toRealPath(), Path.of(actual!!).toRealPath())
  }

  @Test
  fun `a process in the folder of a member takes the environment variables of that member`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    setEnvData(setup.hostProject, "HOST_ENV" to "host")
    setEnvData(setup.members[0], "MEMBER_ENV" to "member")
    val workingDirectory = Path.of(setup.members[0].basePath!!).resolve("src").createDirectories()

    val actual = configureStartupOptions(setup.hostProject, workingDirectory.toString())

    assertEquals(workingDirectory.toString(), actual.workingDirectory)
    assertEquals("member", actual.envVariables["MEMBER_ENV"])
    assertThat(actual.envVariables).doesNotContainKey("HOST_ENV")
  }

  @Test
  fun `a process outside the folders of the projects takes the environment variables of the project of the tab`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    setEnvData(setup.hostProject, "HOST_ENV" to "host")

    val actual = configureStartupOptions(setup.hostProject, createTmpDirectory("outside").toString())

    assertEquals("host", actual.envVariables["HOST_ENV"])
  }

  /** Gives the contextual directories of the host and of the member. */
  private fun maskContextualDirectories(setup: ProjectWorkspaceFixture): Pair<Path, Path> {
    val hostDirectory = Path.of(setup.hostProject.basePath!!, "host-context").createDirectories()
    val memberDirectory = Path.of(setup.members[0].basePath!!, "member-context").createDirectories()
    val customizer = object : TerminalWorkingDirectoryCustomizer {
      override suspend fun getContextualStartWorkingDirectory(project: Project): Path? = when {
        project === setup.hostProject -> hostDirectory
        project === setup.members[0] -> memberDirectory
        else -> null
      }
    }
    ExtensionTestUtil.maskExtensions(TerminalWorkingDirectoryCustomizer.EP_NAME, listOf(customizer), testDisposable)
    return hostDirectory to memberDirectory
  }

  private suspend fun selectFile(setup: ProjectWorkspaceFixture, project: Project, file: VirtualFile) {
    setup.fileEditorManagerOf(project).open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    waitUntil("The workspace must select $file") { setup.workspaceFileEditorManager.selectedCompositeFlow.value?.file == file }
  }

  private suspend fun closeMember(setup: ProjectWorkspaceFixture) {
    setup.closeMember(setup.members[0])
    assertThat(setup.workspace.projects).isEmpty()
  }

  private fun setEnvData(project: Project, env: Pair<String, String>) {
    val provider = TerminalProjectOptionsProvider.getInstance(project)
    val previous = provider.getEnvData()
    provider.setEnvData(EnvironmentVariablesData.create(mapOf(env), true))
    Disposer.register(testDisposable) { provider.setEnvData(previous) }
  }

  private fun createTmpDirectory(prefix: String): Path = Files.createTempDirectory(tempDirectory, prefix)

  private suspend fun findStartDirectoryOfNewTab(project: Project): String? = configureStartupOptions(project, null).workingDirectory

  private suspend fun configureStartupOptions(project: Project, requestedWorkingDirectory: String?): ShellStartupOptions {
    return withContext(Dispatchers.Default) {
      val options = ShellStartupOptions.Builder().shellCommand(listOf("some-shell")).workingDirectory(requestedWorkingDirectory).build()
      LocalOptionsConfigurer.configureStartupOptions(options, project)
    }
  }
}
