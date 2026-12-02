// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.runner

import com.intellij.execution.Platform
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.PathMacroManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.impl.wsl.WslConstants
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.withEnvVars
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.utils.io.deleteRecursively
import com.intellij.util.containers.CollectionFactory
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider
import org.jetbrains.plugins.terminal.runner.LocalOptionsConfigurer
import org.jetbrains.plugins.terminal.runner.LocalTerminalStartCommandBuilder.convertShellPathToCommand
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.startup.TerminalWorkingDirectoryCustomizer
import org.jetbrains.plugins.terminal.util.TerminalEnvironment
import org.jetbrains.plugins.terminal.util.TerminalEnvironment.TERMINAL_EMULATOR
import org.jetbrains.plugins.terminal.util.TerminalEnvironment.TERM_SESSION_ID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.FileSystems
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.pathString
import kotlin.reflect.KMutableProperty0

@TestFor(classes = [LocalOptionsConfigurer::class])
@OptIn(LowLevelLocalMachineAccess::class)
@TestApplication
internal class LocalOptionsConfigurerTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  private lateinit var tempDirectory: Path

  @BeforeEach
  fun setUp() {
    tempDirectory = createTempDirectory("dummy")
    // enable EelApi to not "fix" Unix shell path on Windows
    Registry.get("terminal.use.EelApi").setValue(true, testRootDisposable)
  }

  @AfterEach
  fun tearDown() {
    @Suppress("SSBasedInspection")
    tempDirectory.deleteRecursively()
  }

  @Test
  fun testZsh() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(mutableListOf("/bin/zsh"))
        .envVariables(buildMap {
          put("MY_CUSTOM_ENV1", "MY_CUSTOM_ENV_VALUE1")
        })
        .build(),
      project
    )

    assertEquals(listOf("/bin/zsh"), actual.shellCommand)
    assertEquals(tempDirectory.pathString, actual.workingDirectory)
    assertEquals("JetBrains-JediTerm", actual.envVariables["TERMINAL_EMULATOR"])
    assertTrue(actual.envVariables["TERM_SESSION_ID"].let { !it.isNullOrBlank() })
    assertEquals("MY_CUSTOM_ENV_VALUE1", actual.envVariables["MY_CUSTOM_ENV1"])
  }

  @Test
  fun testBash() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(mutableListOf("/bin/bash"))
        .envVariables(buildMap {
          put("MY_CUSTOM_ENV1", "MY_CUSTOM_ENV_VALUE1")
        })
        .build(),
      project
    )

    assertEquals(listOf("/bin/bash"), actual.shellCommand)
    assertEquals(tempDirectory.pathString, actual.workingDirectory)
    assertEquals("JetBrains-JediTerm", actual.envVariables["TERMINAL_EMULATOR"])
    assertTrue(actual.envVariables["TERM_SESSION_ID"].let { !it.isNullOrBlank() })
    assertEquals("MY_CUSTOM_ENV_VALUE1", actual.envVariables["MY_CUSTOM_ENV1"])
  }

  @Test
  fun testBashDefaults() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    setDefaultShellPath("/bin/bash")

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .envVariables(buildMap {
          put("MY_CUSTOM_ENV1", "MY_CUSTOM_ENV_VALUE1")
        })
        .build(),
      project
    )

    assertEquals(convertShellPathToCommand("/bin/bash"), actual.shellCommand)
    assertEquals(tempDirectory.pathString, actual.workingDirectory)
    assertEquals("JetBrains-JediTerm", actual.envVariables["TERMINAL_EMULATOR"])
    assertTrue(actual.envVariables["TERM_SESSION_ID"].let { !it.isNullOrBlank() })
    assertEquals("MY_CUSTOM_ENV_VALUE1", actual.envVariables["MY_CUSTOM_ENV1"])
  }

  @Test
  fun testShellTerminalProcessTypeUsesSystemEnvironment() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val probeName = "TERMINAL_MINIMAL_ENV_PROBE_${System.nanoTime()}"
    assertThat(System.getenv()).doesNotContainKey(probeName)
    withEnvVars(probeName to "DEFAULT_ENV_VALUE") {

      val actual = LocalOptionsConfigurer.configureStartupOptions(
        ShellStartupOptions.Builder()
          .shellCommand(listOf("some-shell"))
          .processType(TerminalProcessType.SHELL)
          .build(),
        project
      )

      assertThat(actual.envVariables).doesNotContainKey(probeName)
    }
  }

  @Test
  fun testNonShellTerminalProcessTypeUsesEnvironmentMap() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val probeName = "TERMINAL_DEFAULT_ENV_PROBE_${System.nanoTime()}"
    val probeValue = "DEFAULT_ENV_VALUE"
    assertThat(System.getenv()).doesNotContainKey(probeName)
    withEnvVars(probeName to probeValue) {
      val actual = LocalOptionsConfigurer.configureStartupOptions(
        ShellStartupOptions.Builder()
          .shellCommand(listOf("non-shell"))
          .processType(TerminalProcessType.NON_SHELL)
          .build(),
        project
      )

      assertEquals(probeValue, actual.envVariables[probeName])
    }
  }

  @Test
  fun testEnvVariableIsAddedToResultingEnv() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(listOf("some-shell"))
        .envVariables(mapOf("MY_TEST_VAR" to "my_value"))
        .build(),
      project
    )

    assertThat(actual.envVariables).containsEntry("MY_TEST_VAR", "my_value")
  }

  @Test
  fun testEnvVariableOverridesBaseEnvironment() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val probeName = "TERMINAL_ENV_OVERRIDE_PROBE_${System.nanoTime()}"
    assertThat(System.getenv()).doesNotContainKey(probeName)
    withEnvVars(probeName to "BASE_VALUE") {

      val actual = LocalOptionsConfigurer.configureStartupOptions(
        ShellStartupOptions.Builder()
          .shellCommand(listOf("non-shell"))
          .processType(TerminalProcessType.NON_SHELL)
          .envVariables(mapOf(probeName to "OVERRIDE_VALUE"))
          .build(),
        project
      )

      assertThat(actual.envVariables).containsEntry(probeName, "OVERRIDE_VALUE")
    }
  }

  @Test
  fun testRemovedEnvVariableIsDroppedFromParentEnvironment() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val removedName = "TERMINAL_REMOVED_ENV_PROBE_${System.nanoTime()}"
    val keptName = "TERMINAL_KEPT_ENV_PROBE_${System.nanoTime()}"
    assertThat(System.getenv()).doesNotContainKeys(removedName, keptName)
    withEnvVars(removedName to "1", keptName to "1") {
      val actual = configureNonShellWithRemovedEnv(removedName)

      assertThat(actual.envVariables).doesNotContainKey(removedName)
      assertThat(actual.envVariables).containsEntry(keptName, "1")
    }
  }

  @Test
  fun testRemovedEnvVariableKeepsExplicitAndUserDefinedValues() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val explicitName = "TERMINAL_REMOVED_EXPLICIT_ENV_PROBE_${System.nanoTime()}"
    val userDefinedName = "TERMINAL_REMOVED_USER_ENV_PROBE_${System.nanoTime()}"
    setEnvDataForTest(EnvironmentVariablesData.create(mapOf(userDefinedName to "user"), true))
    withEnvVars(explicitName to "parent", userDefinedName to "parent") {
      val actual = configureNonShellWithRemovedEnv(explicitName, userDefinedName, envVariables = mapOf(explicitName to "explicit"))

      assertThat(actual.envVariables).containsEntry(explicitName, "explicit")
      assertThat(actual.envVariables).containsEntry(userDefinedName, "user")
    }
  }

  private fun configureNonShellWithRemovedEnv(vararg removedNames: String, envVariables: Map<String, String> = emptyMap()): ShellStartupOptions {
    return LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(listOf("non-shell"))
        .processType(TerminalProcessType.NON_SHELL)
        .envVariables(envVariables)
        .removedEnvVariables(removedNames.toSet())
        .build(),
      project
    )
  }

  @Test
  fun testUserDefinedEnvValueIsMacroExpanded() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    setEnvDataForTest(EnvironmentVariablesData.create(mapOf("MY_ENV_WITH_MACRO" to $$"$PROJECT_DIR$/sub"), true))

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(listOf("some-shell"))
        .build(),
      project
    )

    val expanded = PathMacroManager.getInstance(project).expandPath($$"$PROJECT_DIR$/sub")
    assertThat(expanded).doesNotContain("PROJECT_DIR")
    assertThat(actual.envVariables).containsEntry("MY_ENV_WITH_MACRO", expanded)
  }

  @Test
  fun testUserDefinedEnvsNotPassedForUntrustedProject() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    setEnvDataForTest(EnvironmentVariablesData.create(mapOf("MY_UNTRUSTED_ENV" to "value"), true))
    TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled {
      TrustedProjects.setProjectTrusted(project, false)
      try {
        val actual = LocalOptionsConfigurer.configureStartupOptions(
          ShellStartupOptions.Builder()
            .shellCommand(listOf("some-shell"))
            .build(),
          project
        )
        assertThat(actual.envVariables).doesNotContainKey("MY_UNTRUSTED_ENV")
      }
      finally {
        // the light project is shared between tests, and the explicit trusted state is application-level
        TrustedProjects.setProjectTrusted(project, true)
      }
    }
  }

  @Test
  fun testPlatformEnvVariablesCannotBeOverridden() {
    setDefaultStartingDirectory(tempDirectory.pathString)

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(listOf("some-shell"))
        .envVariables(mapOf(
          TERMINAL_EMULATOR to "custom-emulator",
          TERM_SESSION_ID to "custom-session-id",
          "TERM" to "custom-term",
        ))
        .build(),
      project
    )

    assertThat(actual.envVariables[TERMINAL_EMULATOR]).isNotEqualTo("custom-emulator")
    assertThat(actual.envVariables[TERM_SESSION_ID]).isNotEqualTo("custom-session-id")
    if (OS.CURRENT != OS.Windows) {
      assertThat(actual.envVariables["TERM"]).isNotEqualTo("custom-term")
    }
  }

  @Test
  fun testWslEnvSetup() {
    doTestWslEnvSetup(
      listOf(),
      null,
      "$TERMINAL_EMULATOR/u:$TERM_SESSION_ID/u"
    )
    doTestWslEnvSetup(
      null,
      null,
      "$TERMINAL_EMULATOR/u:$TERM_SESSION_ID/u"
    )
    doTestWslEnvSetup(
      listOf("MY_CUSTOM_ENV"),
      null,
      "MY_CUSTOM_ENV/u:$TERMINAL_EMULATOR/u:$TERM_SESSION_ID/u"
    )
    doTestWslEnvSetup(
      listOf("Terminal_Emulator"),
      "BASH_ENV/u",
      "BASH_ENV/u:Terminal_Emulator/u:$TERM_SESSION_ID/u"
    )
    doTestWslEnvSetup(
      listOf("Foo", "FOO", "BAR"),
      "PATH/p:BASH_ENV/u:",
      "PATH/p:BASH_ENV/u:Foo/u:BAR/u:$TERMINAL_EMULATOR/u:$TERM_SESSION_ID/u"
    )
    doTestWslEnvSetup(
      null,
      "BASH_ENV/u:",
      "BASH_ENV/u:$TERMINAL_EMULATOR/u:$TERM_SESSION_ID/u"
    )
  }

  private fun doTestWslEnvSetup(
    userDefinedEnvsToPass: List<String>?,
    initialWslEnvValue: String?,
    expectedResultWslEnvValue: String,
  ) {
    val userEnvData = userDefinedEnvsToPass?.let {
      EnvironmentVariablesData.create(userDefinedEnvsToPass.associateWith { "${it}_VALUE" }, true)
    }
    val resultEnvs = CollectionFactory.createCaseInsensitiveStringMap(
      initialWslEnvValue?.let {
        mapOf(WslConstants.WSLENV to initialWslEnvValue)
      }.orEmpty()
    )
    TerminalEnvironment.doSetWslEnv(userEnvData, resultEnvs)
    assertThat(resultEnvs).isEqualTo(mapOf(WslConstants.WSLENV to expectedResultWslEnvValue))
  }

  @Test
  fun testAcceptWorkingDirectoryIfAbsoluteAndExits() {
    val defaultStartingDirectory = tempDirectory.pathString
    setDefaultStartingDirectory(defaultStartingDirectory)
    val defaultShellCommand = listOf("/bin/default-shell")
    setDefaultShellPath(defaultShellCommand.joinToString(separator = " "))
    val customShellCommand = listOf("/bin/custom-shell")
    val tmpDir2 = createTmpDirectory("tmp-dir-2")

    doTestShellPathAndWorkingDirectory(
      null,
      null,
      defaultShellCommand,
      defaultStartingDirectory
    )
    doTestShellPathAndWorkingDirectory(
      null,
      "",
      defaultShellCommand,
      defaultStartingDirectory
    )
    doTestShellPathAndWorkingDirectory(
      customShellCommand,
      ".",
      defaultShellCommand,
      defaultStartingDirectory
    )
    doTestShellPathAndWorkingDirectory(
      customShellCommand,
      "",
      defaultShellCommand,
      defaultStartingDirectory
    )
    doTestShellPathAndWorkingDirectory(
      customShellCommand,
      null,
      customShellCommand,
      defaultStartingDirectory
    )
    doTestShellPathAndWorkingDirectory(
      customShellCommand,
      tmpDir2.pathString,
      customShellCommand,
      tmpDir2.pathString
    )
    doTestShellPathAndWorkingDirectory(
      customShellCommand,
      if (OS.CURRENT.platform == Platform.WINDOWS) "/" else "C:/" /* flipped roots */,
      defaultShellCommand,
      defaultStartingDirectory
    )
    val root = FileSystems.getDefault().rootDirectories.first()
    doTestShellPathAndWorkingDirectory(
      customShellCommand,
      root.pathString,
      customShellCommand,
      root.pathString
    )
  }

  @Test
  fun testContextualWorkingDirectoryOverridesConfiguredDirectory() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    val contextualDirectory = createTmpDirectory("contextual-dir")
    maskWorkingDirectoryCustomizers(contextualDirectory)

    val actual = configureWorkingDirectory(requestedWorkingDirectory = null)

    assertEquals(contextualDirectory.pathString, actual)
  }

  @Test
  fun testContextualWorkingDirectoryIsSkippedWhenNull() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    maskWorkingDirectoryCustomizers(null)

    val actual = configureWorkingDirectory(requestedWorkingDirectory = null)

    assertEquals(tempDirectory.pathString, actual)
  }

  @Test
  fun testNonExistentContextualWorkingDirectoryFallsBackToConfiguredDirectory() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    maskWorkingDirectoryCustomizers(tempDirectory.resolve("does-not-exist"))

    val actual = configureWorkingDirectory(requestedWorkingDirectory = null)

    assertEquals(tempDirectory.pathString, actual)
  }

  @Test
  fun testRequestedWorkingDirectoryOverridesContextualDirectory() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    val requestedDirectory = createTmpDirectory("requested-dir")
    maskWorkingDirectoryCustomizers(createTmpDirectory("contextual-dir"))

    val actual = configureWorkingDirectory(requestedWorkingDirectory = requestedDirectory.pathString)

    assertEquals(requestedDirectory.pathString, actual)
  }

  @Test
  fun testFirstNonNullContextualWorkingDirectoryWins() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    val firstDirectory = createTmpDirectory("first-dir")
    maskWorkingDirectoryCustomizers(null, firstDirectory, createTmpDirectory("second-dir"))

    val actual = configureWorkingDirectory(requestedWorkingDirectory = null)

    assertEquals(firstDirectory.pathString, actual)
  }

  @Test
  fun testContextualWorkingDirectoryIsNotShownInDefaultStartingDirectory() {
    val contextualDirectory = createTmpDirectory("contextual-dir")
    maskWorkingDirectoryCustomizers(contextualDirectory)

    assertThat(TerminalProjectOptionsProvider.getInstance(project).defaultStartingDirectory)
      .isNotEqualTo(contextualDirectory.pathString)
  }

  @Test
  fun testProcessInFolderOfFrameGuestTakesEnvOfFrameGuest() {
    val guestFolder = createTmpDirectory("guest")
    val guest = openFrameGuest(guestFolder)
    setEnvDataForTest(EnvironmentVariablesData.create(mapOf("OWNER_ENV" to "owner"), true))
    setEnvDataForTest(EnvironmentVariablesData.create(mapOf("GUEST_ENV" to "guest"), true), guest)
    val workingDirectory = guestFolder.resolve("src").createDirectories()

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder().shellCommand(listOf("some-shell")).workingDirectory(workingDirectory.pathString).build(),
      project
    )

    assertEquals(workingDirectory.pathString, actual.workingDirectory)
    assertEquals("guest", actual.envVariables["GUEST_ENV"])
    assertFalse(actual.envVariables.containsKey("OWNER_ENV"))
  }

  @Test
  fun testProcessOutsideFoldersOfFrameGuestsTakesEnvOfFrameOwner() {
    openFrameGuest(createTmpDirectory("guest"))
    setEnvDataForTest(EnvironmentVariablesData.create(mapOf("OWNER_ENV" to "owner"), true))

    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder().shellCommand(listOf("some-shell")).workingDirectory(tempDirectory.pathString).build(),
      project
    )

    assertEquals("owner", actual.envVariables["OWNER_ENV"])
  }

  @Test
  fun testNewTabOfFrameOwnerStartsInStartingDirectoryOfActiveFrameGuest() {
    setDefaultStartingDirectory(tempDirectory.pathString)
    val guest = openFrameGuest(createTmpDirectory("guest"))
    val guestStartingDirectory = createTmpDirectory("guest-start")
    setValueForTest(TerminalProjectOptionsProvider.getInstance(guest)::startingDirectory, guestStartingDirectory.pathString)
    WindowManagerEx.getInstanceEx().setActiveProject(guest)

    val actual = configureWorkingDirectory(requestedWorkingDirectory = null)

    assertEquals(guestStartingDirectory.pathString, actual)
  }

  /** Opens a project on [folder] as a frame guest of [project], as a member project of a workspace. */
  private fun openFrameGuest(folder: Path): Project {
    folder.resolve(Project.DIRECTORY_STORE_FOLDER).createDirectories()
    val guest = PlatformTestUtil.loadAndOpenProject(folder, testRootDisposable)
    val windowManager = WindowManagerEx.getInstanceEx()
    windowManager.addFrameGuest(project, guest)
    Disposer.register(testRootDisposable) { windowManager.removeFrameGuest(guest) }
    return guest
  }

  private fun configureWorkingDirectory(requestedWorkingDirectory: String?): String? {
    return LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(listOf("some-shell"))
        .workingDirectory(requestedWorkingDirectory)
        .build(),
      project
    ).workingDirectory
  }

  private fun maskWorkingDirectoryCustomizers(vararg contextualDirectories: Path?) {
    ExtensionTestUtil.maskExtensions(
      TerminalWorkingDirectoryCustomizer.EP_NAME,
      contextualDirectories.map { directory ->
        object : TerminalWorkingDirectoryCustomizer {
          override fun getDefaultStartWorkingDirectory(project: Project): Path? = null
          override suspend fun getContextualStartWorkingDirectory(project: Project): Path? = directory
        }
      },
      testRootDisposable
    )
  }

  private fun doTestShellPathAndWorkingDirectory(
    requestedShellCommand: List<String>?,
    requestedWorkingDirectory: String?,
    expectedShellCommand: List<String>,
    expectedWorkingDirectory: String,
  ) {
    val actual = LocalOptionsConfigurer.configureStartupOptions(
      ShellStartupOptions.Builder()
        .shellCommand(requestedShellCommand)
        .workingDirectory(requestedWorkingDirectory)
        .build(),
      project
    )
    assertEquals(expectedShellCommand, actual.shellCommand)
    assertEquals(expectedWorkingDirectory, actual.workingDirectory)
  }

  @Suppress("SameParameterValue")
  private fun createTmpDirectory(prefix: String? = null): Path {
    val dir = createTempDirectory(prefix)
    Disposer.register(testRootDisposable) {
      try {
        dir.deleteRecursively()
      }
      catch (e: Throwable) {
        LOG.warn(e)
      }
    }
    return dir
  }

  private fun setDefaultStartingDirectory(startingDirectory: String) {
    setValueForTest(TerminalProjectOptionsProvider.getInstance(project)::startingDirectory, startingDirectory)
  }

  private fun setDefaultShellPath(shellPath: String) {
    setValueForTest(TerminalProjectOptionsProvider.getInstance(project)::shellPath, shellPath)
  }

  private fun <V> setValueForTest(prop: KMutableProperty0<V>, newValue: V) {
    val prevValue = prop.get()
    prop.set(newValue)
    Disposer.register(testRootDisposable) {
      prop.set(prevValue)
    }
  }

  private fun setEnvDataForTest(envData: EnvironmentVariablesData, project: Project = this.project) {
    val provider = TerminalProjectOptionsProvider.getInstance(project)
    val prevValue = provider.getEnvData()
    provider.setEnvData(envData)
    Disposer.register(testRootDisposable) {
      provider.setEnvData(prevValue)
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val LOG = logger<LocalOptionsConfigurerTest>()
  }
}
