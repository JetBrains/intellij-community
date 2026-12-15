// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.settings

import com.intellij.configurationStore.saveSettings
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.impl.stores.stateStore
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.eel.isWindows
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelType
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil.setStartOptionsInTest
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.ProjectWorkspaceFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter
import com.intellij.util.xmlb.XmlSerializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider
import org.jetbrains.plugins.terminal.settings.TerminalLocalOptions
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.settings.getEffectiveShellCommandLine
import org.jetbrains.plugins.terminal.settings.impl.TerminalWorkspaceOptionsStorage
import org.jetbrains.plugins.terminal.startup.TerminalWorkingDirectoryCustomizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * The start options of a usual project, of a workspace whose host is not a project of the workspace, as in JetBrains
 * Light, and their trust. The Eel of the run gives a local or a non-local Start directory.
 */
@TestFor(classes = [TerminalWorkspaceOptionsProvider::class, TerminalWorkspaceOptionsStorage::class])
@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalWorkspaceOptionsProviderTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()
  private val tempDirectory: Path by tempPathFixture()
  private val workspaceFixture = projectWorkspaceFixture("lib")

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  private val options: TerminalWorkspaceOptionsProvider
    get() = TerminalWorkspaceOptionsProvider.getInstance(project)

  private val storage: TerminalWorkspaceOptionsStorage
    get() = TerminalWorkspaceOptionsStorage.getInstance(project.workspace)

  private val isLocal: Boolean
    get() = eelHolder.type == EelType.Local

  @Test
  fun `an updated Start directory is stored as text`(): Unit = timeoutRunBlocking {
    val startingDirectory = createTmpDirectory("start")

    setStartOptions(startingDirectory, shellCommandLine = null)

    assertEquals(startingDirectory, options.startingDirectory)
    assertEquals(startingDirectory.toString(), storage.state.startingDirectory)
  }

  @Test
  fun `a null Start directory stores no value`(): Unit = timeoutRunBlocking {
    setStartOptions(createTmpDirectory("start"), shellCommandLine = null)

    options.updateStartOptions(startingDirectory = null, shellCommandLine = null)

    assertNull(options.startingDirectory)
    assertNull(storage.state.startingDirectory)
  }

  @Test
  fun `a blank stored Start directory gives no Start directory`() {
    setStoredStartingDirectory("  ")

    assertNull(options.startingDirectory)
  }

  @Test
  fun `an invalid stored Start directory gives no Start directory`() {
    setStoredStartingDirectory("a" + Char(0) + "b")

    assertNull(options.startingDirectory)
  }

  @Test
  fun `the folder of the project is the default Start directory`(): Unit = timeoutRunBlocking {
    maskDefaultStartingDirectory { null }

    assertEquals(Path.of(project.basePath!!).toRealPath(), options.getDefaultStartingDirectory().toRealPath())
  }

  @Test
  fun `a customizer gives the default Start directory`(): Unit = timeoutRunBlocking {
    val customized = createTmpDirectory("customized")
    maskDefaultStartingDirectory { customized }

    assertEquals(customized, options.getDefaultStartingDirectory())
  }

  @Test
  fun `the default Start directory follows a changed customizer`(): Unit = timeoutRunBlocking {
    val first = createTmpDirectory("first")
    val second = createTmpDirectory("second")
    var customized = first
    maskDefaultStartingDirectory { customized }
    assertEquals(first, options.getDefaultStartingDirectory())

    customized = second

    assertEquals(second, options.getDefaultStartingDirectory())
  }

  @Test
  fun `a contextual directory is not the default Start directory`(): Unit = timeoutRunBlocking {
    val contextual = createTmpDirectory("contextual")
    val customizer = object : TerminalWorkingDirectoryCustomizer {
      override suspend fun getContextualStartWorkingDirectory(project: Project): Path = contextual
    }
    ExtensionTestUtil.maskExtensions(TerminalWorkingDirectoryCustomizer.EP_NAME, listOf(customizer), testRootDisposable)

    assertThat(options.getDefaultStartingDirectory()).isNotEqualTo(contextual)
  }

  @Test
  fun `the primary project of a workspace gives the default Start directory`(): Unit = timeoutRunBlocking {
    maskDefaultStartingDirectory { null }
    val setup = workspaceFixture.get()

    val actual = TerminalWorkspaceOptionsProvider.getInstance(setup.hostProject).getDefaultStartingDirectory()

    assertEquals(Path.of(setup.members[0].basePath!!).toRealPath(), actual.toRealPath())
  }

  @Test
  fun `a workspace with no project gives the local user home as the default Start directory`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    closeMember(setup)

    val actual = TerminalWorkspaceOptionsProvider.getInstance(setup.hostProject).getDefaultStartingDirectory()

    assertEquals(Path.of(System.getProperty("user.home")), actual)
  }

  @Test
  fun `the shell command line is stored for the environment of the Start directory`(): Unit = timeoutRunBlocking {
    val localShellCommandLine = TerminalLocalOptions.getInstance().shellPath

    setStartOptions(createTmpDirectory("start"), "/bin/custom-shell")

    assertEquals("/bin/custom-shell", options.getShellCommandLine())
    if (isLocal) {
      assertEquals("/bin/custom-shell", TerminalLocalOptions.getInstance().shellPath)
      assertNull(storage.state.shellCommandLine)
    }
    else {
      assertEquals("/bin/custom-shell", storage.state.shellCommandLine)
      assertEquals(localShellCommandLine, TerminalLocalOptions.getInstance().shellPath)
    }
  }

  @Test
  fun `the effective shell command line is the shell command line of the user`(): Unit = timeoutRunBlocking {
    setStartOptions(createTmpDirectory("start"), "/bin/custom-shell -l")

    assertEquals("/bin/custom-shell -l", options.getEffectiveShellCommandLine())
  }

  @Test
  fun `the effective shell command line is the default one without a shell command line of the user`(): Unit = timeoutRunBlocking {
    setStartOptions(createTmpDirectory("start"), " ")

    assertNull(options.getShellCommandLine())
    assertEquals(options.getDefaultShellCommandLine(), options.getEffectiveShellCommandLine())
  }

  @Test
  fun `the default shell command line of a Windows environment is PowerShell`(): Unit = timeoutRunBlocking {
    setStartOptions(createTmpDirectory("start"), shellCommandLine = null)

    val actual = options.getDefaultShellCommandLine()

    if (eelHolder.eel.descriptor.osFamily.isWindows) {
      assertEquals("powershell.exe", actual)
    }
    else {
      assertThat(actual).startsWith("/")
    }
  }

  @Test
  fun `a usual project keeps the start options in its workspace file`(): Unit = timeoutRunBlocking {
    val startingDirectory = createTmpDirectory("start")
    setStartOptions(startingDirectory, "/bin/custom-shell")

    val text = saveAndReadWorkspaceFile(project)

    // the store writes the path with a path macro, so the text holds only its last name
    assertThat(text).contains(TerminalWorkspaceOptionsStorage.COMPONENT_NAME, startingDirectory.fileName.toString())
    if (isLocal) {
      assertThat(text).doesNotContain("/bin/custom-shell")
    }
    else {
      assertThat(text).contains("/bin/custom-shell")
    }
  }

  @Test
  fun `a workspace keeps the start options in the store of its host, and no member stores them`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    val startingDirectory = createTmpDirectory("start")
    assertThat(TerminalWorkspaceOptionsProvider.getInstance(setup.members[0]))
      .isSameAs(TerminalWorkspaceOptionsProvider.getInstance(setup.hostProject))

    setStartOptionsInTest(setup.members[0], startingDirectory, shellCommandLine = null, testRootDisposable)

    assertThat(saveAndReadWorkspaceFile(setup.hostProject)).contains(TerminalWorkspaceOptionsStorage.COMPONENT_NAME, startingDirectory.fileName.toString())
    assertThat(saveAndReadWorkspaceFile(setup.members[0])).doesNotContain(TerminalWorkspaceOptionsStorage.COMPONENT_NAME)
  }

  @Test
  fun `a standalone project copies its old start options once`() {
    val oldStartingDirectory = createTmpDirectory("old").toString()
    setOldProjectState(project, oldStartingDirectory, "/bin/old-shell")

    assertEquals(TerminalWorkspaceOptionsStorage.State(oldStartingDirectory, "/bin/old-shell", isProjectStateCopied = true), storage.state)

    storage.update { it.copy(startingDirectory = null, shellCommandLine = null) }
    val savedState = XmlSerializer.deserialize(XmlSerializer.serialize(storage.state), TerminalWorkspaceOptionsStorage.State::class.java)
    storage.loadState(savedState)
    assertEquals(TerminalWorkspaceOptionsStorage.State(isProjectStateCopied = true), storage.state)
  }

  @Test
  fun `a workspace of member projects copies no project state`() {
    val setup = workspaceFixture.get()
    setOldProjectState(setup.members[0], createTmpDirectory("old").toString(), "/bin/old-shell")

    assertEquals(TerminalWorkspaceOptionsStorage.State(), TerminalWorkspaceOptionsStorage.getInstance(setup.workspace).state)
  }

  @Test
  fun `the default project copies no project state`() {
    val defaultProject = ProjectManager.getInstance().defaultProject
    setOldProjectState(defaultProject, createTmpDirectory("old").toString(), "/bin/old-shell")

    assertEquals(TerminalWorkspaceOptionsStorage.State(), TerminalWorkspaceOptionsStorage.getInstance(defaultProject.workspace).state)
  }

  @Test
  fun `a shell command line of the workspace does not apply in an untrusted project`(): Unit = timeoutRunBlocking {
    setStartOptions(createTmpDirectory("start"), "/bin/custom-shell")

    setTrustedInTest(project, false)

    assertEquals(if (isLocal) "/bin/custom-shell" else null, options.getShellCommandLine())
    assertEquals(if (isLocal) "/bin/custom-shell" else options.getDefaultShellCommandLine(), options.getEffectiveShellCommandLine())
  }

  @Test
  fun `a shell command line of the workspace does not apply when a member of the workspace is untrusted`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    val workspaceOptions = TerminalWorkspaceOptionsProvider.getInstance(setup.hostProject)
    setStartOptionsInTest(setup.hostProject, createTmpDirectory("start"), "/bin/custom-shell", testRootDisposable)

    setTrustedInTest(setup.members[0], false)

    assertEquals(if (isLocal) "/bin/custom-shell" else null, workspaceOptions.getShellCommandLine())
  }

  @Test
  fun `a copied shell command line of an untrusted project does not apply`(): Unit = timeoutRunBlocking {
    val localShellCommandLine = TerminalLocalOptions.getInstance().shellPath
    setOldProjectState(project, createTmpDirectory("old").toString(), "/bin/old-shell")
    setTrustedInTest(project, false)

    assertEquals(if (isLocal) localShellCommandLine else null, options.getShellCommandLine())
  }

  @Test
  fun `a shell command line of the workspace applies in a workspace with no project`(): Unit = timeoutRunBlocking {
    val setup = workspaceFixture.get()
    closeMember(setup)

    setStartOptionsInTest(setup.hostProject, createTmpDirectory("start"), "/bin/custom-shell", testRootDisposable)

    assertEquals("/bin/custom-shell", TerminalWorkspaceOptionsProvider.getInstance(setup.hostProject).getShellCommandLine())
  }

  @Test
  fun `a state of default values is not written`() {
    val element = XmlSerializer.serialize(TerminalWorkspaceOptionsStorage.State(), SkipDefaultsSerializationFilter())

    assertThat(element.children).isEmpty()
    assertThat(element.attributes).isEmpty()
  }

  @Test
  fun `an update changes the modification count`() {
    val countBefore = storage.stateModificationCount

    storage.update { it.copy(startingDirectory = "/some/directory") }

    assertThat(storage.stateModificationCount).isGreaterThan(countBefore)
  }

  private fun createTmpDirectory(prefix: String): Path = Files.createTempDirectory(tempDirectory, prefix)

  private fun setStartOptions(startingDirectory: Path?, shellCommandLine: String?) {
    setStartOptionsInTest(project, startingDirectory, shellCommandLine, testRootDisposable)
  }

  private fun setStoredStartingDirectory(text: String) {
    val previous = storage.state
    storage.update { it.copy(startingDirectory = text) }
    Disposer.register(testRootDisposable) { storage.update { previous } }
  }

  /** Sets the old start options of [project], which a workspace copies at its first load. */
  @Suppress("DEPRECATION")
  private fun setOldProjectState(project: Project, startingDirectory: String, shellPath: String) {
    val state = TerminalProjectOptionsProvider.getInstance(project).state
    val previous = state.startingDirectory to state.shellPath
    state.startingDirectory = startingDirectory
    state.shellPath = shellPath
    Disposer.register(testRootDisposable) {
      state.startingDirectory = previous.first
      state.shellPath = previous.second
    }
  }

  private fun setTrustedInTest(project: Project, trusted: Boolean) {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(testRootDisposable)
    TrustedProjects.setProjectTrusted(project, trusted)
    Disposer.register(testRootDisposable) { TrustedProjects.setProjectTrusted(project, true) }
  }

  private suspend fun closeMember(setup: ProjectWorkspaceFixture) {
    setup.closeMember(setup.members[0])
    assertThat(setup.workspace.projects).isEmpty()
  }

  private suspend fun saveAndReadWorkspaceFile(project: Project): String {
    saveSettings(project, forceSavingAllSettings = true)
    val file = project.stateStore.storageManager.expandMacro(StoragePathMacros.WORKSPACE_FILE)
    return withContext(Dispatchers.IO) { if (file.exists()) file.readText() else "" }
  }

  private fun maskDefaultStartingDirectory(directory: () -> Path?) {
    val customizer = object : TerminalWorkingDirectoryCustomizer {
      override fun getDefaultStartWorkingDirectory(project: Project): Path? = directory()
    }
    ExtensionTestUtil.maskExtensions(TerminalWorkingDirectoryCustomizer.EP_NAME, listOf(customizer), testRootDisposable)
  }
}
