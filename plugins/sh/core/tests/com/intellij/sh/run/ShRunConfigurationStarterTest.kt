// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.BeforeRunTask
import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.openapi.Disposable
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.platform.project.projectId
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private const val PARALLEL_RUNS = 20

private val TEST_BEFORE_RUN_TASK = Key.create<TestBeforeRunTask>("ShRunConfigurationStarterTest.BeforeRunTask")

private class TestBeforeRunTask : BeforeRunTask<TestBeforeRunTask>(TEST_BEFORE_RUN_TASK)

private fun enabledBeforeRunTask(): BeforeRunTask<*> = TestBeforeRunTask().apply { isEnabled = true }

private const val FAKE_DEFAULT_SHELL = "/bin/fake-default-shell"

/** Gives the [shell] and counts the calls, and the calls under a read lock, of the default shell. */
private class FakeDefaultShellPathProvider : ShDefaultShellPathProvider {
  @Volatile
  var shell: String = FAKE_DEFAULT_SHELL
  @Volatile
  var startupArguments: String = ""
  val calls = AtomicInteger()
  val callsUnderReadLock = AtomicInteger()

  @Deprecated("Deprecated in Java")
  override fun getDefaultShell(): String = "${getDefaultShellExecutable()} $startupArguments".trimEnd()

  override fun getDefaultShellExecutable(): String {
    calls.incrementAndGet()
    if (ApplicationManager.getApplication().isReadAccessAllowed) {
      callsUnderReadLock.incrementAndGet()
    }
    return shell
  }
}

@TestApplication
internal class ShRunConfigurationStarterTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
    private val scriptFixture = sourceRootFixture.psiFileFixture("starter.sh", "echo test")
    private val textFixture = sourceRootFixture.psiFileFixture("starter.txt", "echo test")
    private val shebangFixture = sourceRootFixture.psiFileFixture("hello.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val longShebangFixture = sourceRootFixture.psiFileFixture("tool.py", "#!/usr/bin/env -S uv run --script\nprint(1)\n")
    private val temporaryShebangFixture = sourceRootFixture.psiFileFixture("temporary.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val savedShebangFixture = sourceRootFixture.psiFileFixture("saved.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val temporaryShellFixture = sourceRootFixture.psiFileFixture("temporary.sh", "#!/bin/bash\necho 1\n")
    private val contextShellFixture = sourceRootFixture.psiFileFixture("context.sh", "#!/bin/bash\necho 1\n")
    private val savedShellFixture = sourceRootFixture.psiFileFixture("saved.sh", "#!/bin/bash\necho 1\n")
    private val noShebangShellFixture = sourceRootFixture.psiFileFixture("removed.sh", "#!/bin/bash -e\necho 1\n")
    private val editedShellFixture = sourceRootFixture.psiFileFixture("edited.sh", "#!/bin/bash\necho 1\n")
    private val canceledEditFixture = sourceRootFixture.psiFileFixture("cancel-edit.sh", "#!/bin/bash\necho 1\n")
  }

  private val project get() = projectFixture.get()

  private val starter get() = project.service<ShRunConfigurationStarter>() as ShRunConfigurationStarterImpl

  private val defaultShell = FakeDefaultShellPathProvider()

  private val disposable: Disposable = Disposer.newDisposable()

  @BeforeEach
  fun setUp() {
    project.registerOrReplaceServiceInstance(ShDefaultShellPathProvider::class.java, defaultShell, disposable)
  }

  /** Removes each Shell Script configuration, so a failed test leaves none in the shared project. */
  @AfterEach
  fun tearDown() {
    Disposer.dispose(disposable)
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        val runManager = RunManager.getInstance(project)
        for (settings in runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())) {
          runManager.removeConfiguration(settings)
        }
      }
    }
    assertThat(defaultShell.callsUnderReadLock.get()).describedAs("calls of the default shell under a read lock").isZero()
  }

  @Test
  fun `a shell file without a shebang gets the default shell`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(scriptFixture.get())!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
      assertThat(configuration.interpreterOptions).isEmpty()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a shell file without a shebang ignores terminal startup arguments`(): Unit = timeoutRunBlocking {
    defaultShell.startupArguments = "--login"

    val configuration = starter.prepare(scriptFixture.get())!!.configuration as ShRunConfiguration

    assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
    assertThat(configuration.interpreterOptions).isEmpty()
  }

  @Test
  fun `a default shell that is a command name passes the check of the configuration`(): Unit = timeoutRunBlocking {
    defaultShell.shell = "zsh"
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(scriptFixture.get())!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo("zsh")
      configuration.checkConfiguration()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a saved configuration of a shell file without a shebang does not resolve the default shell`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val script = scriptFixture.get()
    val settings = starter.prepare(script)!!
    try {
      withContext(Dispatchers.EDT) {
        runManager.makeStable(settings)
      }
      defaultShell.calls.set(0)

      assertThat(starter.prepare(script)).isSameAs(settings)
      assertThat(defaultShell.calls.get()).isZero()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a saved configuration with a last slash in its paths is found`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val script = scriptFixture.get()
    val settings = starter.prepare(script)!!
    try {
      withContext(Dispatchers.EDT) {
        runManager.makeStable(settings)
      }
      val configuration = settings.configuration as ShRunConfiguration
      configuration.scriptWorkingDirectory = script.virtualFile.parent.path + "/"

      assertThat(starter.prepare(script)).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a script file gets one temporary configuration, and a second run reuses it`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(script)!!
    try {
      assertThat(settings.isTemporary).isTrue()
      assertThat((settings.configuration as ShRunConfiguration).scriptPath).isEqualTo(script.virtualFile.path)
      assertThat(runManager.hasSettings(settings)).isTrue()
      if (runManager.shouldSetRunConfigurationFromContext()) {
        assertThat(runManager.selectedConfiguration).isSameAs(settings)
      }

      assertThat(starter.prepare(script)).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a command gets one temporary configuration with the name, and a second run reuses it`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val settings = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(settings.isTemporary).isTrue()
      assertThat(settings.name).isEqualTo("README.md: bash")
      assertThat(configuration.isExecuteScriptFile).isFalse()
      assertThat(configuration.scriptText).isEqualTo("echo test")
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory)
      assertThat(configuration.scriptTextShell).isEqualTo("bash")
      assertThat(configuration.isMarkdownCodeBlock).isTrue()

      assertThat(starter.prepareCommand("echo test", directory, "README.md: bash", "bash")).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a repeated Markdown command stays when the temporary configuration limit is exceeded`(): Unit = timeoutRunBlocking {
    val limit = "temporary.configurations.limit"
    val previousLimit = AdvancedSettings.getInt(limit)
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    withContext(Dispatchers.EDT) { AdvancedSettings.setInt(limit, 2) }
    try {
      val first = starter.prepareCommand("echo first", directory, "README.md: bash", "bash")
      val second = starter.prepareCommand("echo second", directory, "README.md: bash", "bash")
      assertThat(starter.prepareCommand("echo first", directory, "README.md: bash", "bash")).isSameAs(first)

      val third = starter.prepareCommand("echo third", directory, "README.md: bash", "bash")

      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyInAnyOrder(first, third)
      assertThat(runManager.hasSettings(second)).isFalse()
    }
    finally {
      withContext(Dispatchers.EDT) { AdvancedSettings.setInt(limit, previousLimit) }
    }
  }

  @Test
  fun `the same command in another Markdown file gets its own configuration`(): Unit = timeoutRunBlocking {
    val directory = project.basePath!!
    val readme = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    val contributing = starter.prepareCommand("echo test", directory, "CONTRIBUTING.md: bash", "bash")

    assertThat(contributing).isNotSameAs(readme)
    assertThat(contributing.name).isEqualTo("CONTRIBUTING.md: bash")
    assertThat(starter.prepareCommand("echo test", directory, "CONTRIBUTING.md: bash", "bash")).isSameAs(contributing)
  }

  @Test
  fun `the API of the frontend adds the command configuration to the project of the id`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    service<ShRunConfigurationStarterApi>().addCommand(project.projectId(), "echo api", directory, "README.md: bash", "bash")
    val settings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(settings.isTemporary).isTrue()
      assertThat(configuration.isMarkdownCodeBlock).isTrue()
      assertThat(configuration.scriptText).isEqualTo("echo api")
      assertThat(configuration.scriptTextShell).isEqualTo("bash")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a command does not reuse a matching configuration that it did not create`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val userSettings = runManager.createConfiguration("user", ShConfigurationType.getInstance())
    val userConfiguration = userSettings.configuration as ShRunConfiguration
    userConfiguration.isExecuteScriptFile = false
    userConfiguration.isExecuteInTerminal = false
    userConfiguration.scriptText = "echo test"
    userConfiguration.scriptTextShell = "bash"
    userConfiguration.scriptWorkingDirectory = directory
    withContext(Dispatchers.EDT) {
      runManager.addConfiguration(userSettings)
    }
    val settings = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    try {
      assertThat(settings).isNotSameAs(userSettings)
      assertThat(settings.isTemporary).isTrue()
      assertThat((settings.configuration as ShRunConfiguration).isExecuteInTerminal).isTrue()
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyInAnyOrder(userSettings, settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
        runManager.removeConfiguration(userSettings)
      }
    }
  }

  @Test
  fun `a command configuration runs in the terminal without the environment and the before-run tasks of the template`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val template = runManager.getConfigurationTemplate(ShConfigurationType.getInstance()).configuration as ShRunConfiguration
    val templateTasks = listOf(enabledBeforeRunTask())
    val templateEnvData = EnvironmentVariablesData.create(mapOf("FROM_TEMPLATE" to "1"), false)
    val oldExecuteInTerminal = template.isExecuteInTerminal
    val oldEnvData = template.envData
    val oldTasks = template.beforeRunTasks
    template.isExecuteInTerminal = false
    template.envData = templateEnvData
    template.beforeRunTasks = templateTasks
    try {
      val settings = starter.prepareCommand("echo template", directory, "README.md: bash", "bash")
      try {
        val configuration = settings.configuration as ShRunConfiguration
        assertThat(configuration.isExecuteInTerminal).isTrue()
        assertThat(configuration.envData).isEqualTo(EnvironmentVariablesData.DEFAULT)
        assertThat(configuration.beforeRunTasks).isEmpty()

        assertThat(template.isExecuteInTerminal).isFalse()
        assertThat(template.envData).isEqualTo(templateEnvData)
        assertThat(template.beforeRunTasks).isEqualTo(templateTasks)
      }
      finally {
        withContext(Dispatchers.EDT) {
          runManager.removeConfiguration(settings)
        }
      }
    }
    finally {
      template.isExecuteInTerminal = oldExecuteInTerminal
      template.envData = oldEnvData
      template.beforeRunTasks = oldTasks
    }
  }

  @Test
  fun `a command does not reuse its configuration with a changed run in the terminal, environment or before-run task`(): Unit = timeoutRunBlocking {
    val changes = mapOf<String, (ShRunConfiguration) -> Unit>(
      "no terminal" to { it.isExecuteInTerminal = false },
      "an environment variable" to { it.envData = EnvironmentVariablesData.create(mapOf("CHANGED" to "1"), true) },
      "no parent environment" to { it.envData = EnvironmentVariablesData.create(emptyMap(), false) },
      "a before-run task" to { it.beforeRunTasks = listOf(enabledBeforeRunTask()) },
    )
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    for ((change, apply) in changes) {
      val changed = starter.prepareCommand("echo changed", directory, "README.md: bash", "bash")
      val configuration = changed.configuration as ShRunConfiguration
      apply(configuration)
      val expectedState = configuration.clone() as ShRunConfiguration
      val settings = starter.prepareCommand("echo changed", directory, "README.md: bash", "bash")
      try {
        assertThat(settings).describedAs(change).isNotSameAs(changed)
        assertThat(configuration.isExecuteInTerminal).describedAs(change).isEqualTo(expectedState.isExecuteInTerminal)
        assertThat(configuration.envData).describedAs(change).isEqualTo(expectedState.envData)
        assertThat(configuration.beforeRunTasks).describedAs(change).isEqualTo(expectedState.beforeRunTasks)
      }
      finally {
        withContext(Dispatchers.EDT) {
          runManager.removeConfiguration(settings)
          runManager.removeConfiguration(changed)
        }
      }
    }
  }

  @Test
  fun `parallel runs of one command get one configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val settings = (1..PARALLEL_RUNS).map {
      async(Dispatchers.Default) { starter.prepareCommand("echo parallel", directory, "README.md: bash", "bash") }
    }.awaitAll()
    try {
      assertThat(settings.distinct()).hasSize(1)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings.first())
      assertThat(settings.first().name).isEqualTo("README.md: bash")
    }
    finally {
      withContext(Dispatchers.EDT) {
        settings.distinct().forEach(runManager::removeConfiguration)
      }
    }
  }

  @Test
  fun `parallel runs of one script file get one configuration`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = (1..PARALLEL_RUNS).map {
      async(Dispatchers.Default) { starter.prepare(script)!! }
    }.awaitAll()
    try {
      assertThat(settings.distinct()).hasSize(1)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings.first())
    }
    finally {
      withContext(Dispatchers.EDT) {
        settings.distinct().forEach(runManager::removeConfiguration)
      }
    }
  }

  @Test
  fun `the same command in another shell gets its own configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val bash = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    val zsh = starter.prepareCommand("echo test", directory, "README.md: zsh", "zsh")
    val defaultShell = starter.prepareCommand("echo test", directory, "README.md", null)
    try {
      assertThat(listOf(bash, zsh, defaultShell)).doesNotHaveDuplicates()
      assertThat((zsh.configuration as ShRunConfiguration).scriptTextShell).isEqualTo("zsh")
      assertThat((defaultShell.configuration as ShRunConfiguration).scriptTextShell).isEmpty()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(bash)
        runManager.removeConfiguration(zsh)
        runManager.removeConfiguration(defaultShell)
      }
    }
  }

  @Test
  fun `another command of the same file gets a unique name`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val first = starter.prepareCommand("echo one", directory, "README.md: bash", "bash")
    val second = starter.prepareCommand("echo two", directory, "README.md: bash", "bash")
    try {
      assertThat(second).isNotSameAs(first)
      assertThat(second.name).isNotEqualTo(first.name).startsWith("README.md: bash")
      assertThat(starter.prepareCommand("echo two", directory, "README.md: bash", "bash")).isSameAs(second)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(first)
        runManager.removeConfiguration(second)
      }
    }
  }

  @Test
  fun `a file of another language with a shebang gets a configuration with the interpreter of the shebang`(): Unit = timeoutRunBlocking {
    val file = shebangFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(settings.isTemporary).isTrue()
      assertThat(settings.name).isEqualTo("hello.py")
      assertThat(configuration.isExecuteScriptFile).isTrue()
      assertThat(configuration.scriptPath).isEqualTo(file.virtualFile.path)
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(file.virtualFile.parent.path)
      assertThat(configuration.interpreterPath).isEqualTo("/usr/bin/env")
      assertThat(configuration.interpreterOptions).isEqualTo("python3")

      assertThat(starter.prepare(file)).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a file of another language takes the first word of a long shebang as the interpreter`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(longShebangFixture.get())!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo("/usr/bin/env")
      assertThat(configuration.interpreterOptions).isEqualTo("-S uv run --script")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a temporary configuration of a file gets the interpreter of a changed shebang`(): Unit = timeoutRunBlocking {
    val file = temporaryShebangFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      setText(file, "#!/usr/bin/env ruby\nputs 1\n")

      assertThat(starter.prepare(file)).isSameAs(settings)
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo("/usr/bin/env")
      assertThat(configuration.interpreterOptions).isEqualTo("ruby")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a saved configuration of a file keeps its interpreter after a change of the shebang`(): Unit = timeoutRunBlocking {
    val file = savedShebangFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      withContext(Dispatchers.EDT) {
        runManager.makeStable(settings)
      }
      setText(file, "#!/usr/bin/env ruby\nputs 1\n")

      assertThat(starter.prepare(file)).isSameAs(settings)
      assertThat((settings.configuration as ShRunConfiguration).interpreterOptions).isEqualTo("python3")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a temporary configuration of a shell file gets the interpreter of a changed shebang`(): Unit = timeoutRunBlocking {
    val file = temporaryShellFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      assertThat((settings.configuration as ShRunConfiguration).interpreterPath).isEqualTo("/bin/bash")
      setText(file, "#!/bin/zsh -e\necho 1\n")

      assertThat(starter.prepare(file)).isSameAs(settings)
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo("/bin/zsh")
      assertThat(configuration.interpreterOptions).isEqualTo("-e")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a temporary configuration from the context menu gets the interpreter of a changed shebang`(): Unit = timeoutRunBlocking {
    val file = contextShellFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = readAction {
      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      RunConfigurationProducer.EP_NAME.extensionList
        .single { it.configurationType == ShConfigurationType.getInstance() }
        .createConfigurationFromContext(context)!!.configurationSettings
    }
    withContext(Dispatchers.EDT) {
      runManager.setTemporaryConfiguration(settings)
    }
    try {
      setText(file, "#!/bin/zsh -e\necho 1\n")

      assertThat(starter.prepare(file)).isSameAs(settings)
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo("/bin/zsh")
      assertThat(configuration.interpreterOptions).isEqualTo("-e")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a temporary configuration of a shell file gets the default shell after a removal of the shebang`(): Unit = timeoutRunBlocking {
    val file = noShebangShellFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      assertThat((settings.configuration as ShRunConfiguration).interpreterOptions).isEqualTo("-e")
      setText(file, "echo 1\n")

      assertThat(starter.prepare(file)).isSameAs(settings)
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
      assertThat(configuration.interpreterOptions).isEmpty()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a temporary configuration keeps the interpreter that the user set`(): Unit = timeoutRunBlocking {
    val file = editedShellFixture.get()
    val settings = starter.prepare(file)!!
    val configuration = settings.configuration as ShRunConfiguration
    assertThat(configuration.isInterpreterFromFile).isTrue()

    configuration.interpreterPath = configuration.interpreterPath
    configuration.interpreterOptions = configuration.interpreterOptions
    assertThat(configuration.isInterpreterFromFile).describedAs("the mark after an apply without a change").isTrue()

    configuration.interpreterPath = "/opt/homebrew/bin/bash"
    configuration.interpreterOptions = "-x"
    assertThat(configuration.isInterpreterFromFile).isFalse()

    assertThat(starter.prepare(file)).isSameAs(settings)
    assertThat(settings.isTemporary).isTrue()
    assertThat(configuration.interpreterPath).isEqualTo("/opt/homebrew/bin/bash")
    assertThat(configuration.interpreterOptions).isEqualTo("-x")
  }

  @Test
  fun `a saved configuration of a shell file keeps its interpreter after a change of the shebang`(): Unit = timeoutRunBlocking {
    val file = savedShellFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      withContext(Dispatchers.EDT) {
        runManager.makeStable(settings)
      }
      setText(file, "#!/bin/zsh\necho 1\n")

      assertThat(starter.prepare(file)).isSameAs(settings)
      assertThat((settings.configuration as ShRunConfiguration).interpreterPath).isEqualTo("/bin/bash")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a file of another language without a shebang gets no configuration`(): Unit = timeoutRunBlocking {
    assertThat(starter.prepare(textFixture.get())).isNull()
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
  }

  @Test
  fun `OK in the editor dialog adds a new configuration of a file as a saved configuration`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val title = interceptEditorDialog(ok = true)

    assertThat(starter.edit(script)).isTrue()

    assertThat(title.get()).isEqualTo("Create Run Configuration: 'starter.sh'")
    val settings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
    assertThat(settings.isTemporary).isFalse()
    assertThat((settings.configuration as ShRunConfiguration).scriptPath).isEqualTo(script.virtualFile.path)
    assertThat(runManager.selectedConfiguration).isSameAs(settings)
  }

  @Test
  fun `Cancel in the editor dialog adds no configuration`(): Unit = timeoutRunBlocking {
    interceptEditorDialog(ok = false)

    assertThat(starter.edit(scriptFixture.get())).isTrue()

    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
  }

  @Test
  fun `Cancel preserves the interpreter of an existing temporary configuration`(): Unit = timeoutRunBlocking {
    val file = canceledEditFixture.get()
    val settings = starter.prepare(file)!!
    val configuration = settings.configuration as ShRunConfiguration
    assertThat(settings.isTemporary).isTrue()
    assertThat(configuration.isInterpreterFromFile).isTrue()
    setText(file, "#!/bin/zsh -e\necho 1\n")
    val title = interceptEditorDialog(ok = false)

    assertThat(starter.edit(file)).isTrue()

    assertThat(title.get()).isEqualTo("Edit Run Configuration: 'cancel-edit.sh'")
    assertThat(configuration.interpreterPath).isEqualTo("/bin/bash")
    assertThat(configuration.interpreterOptions).isEmpty()

    assertThat(starter.prepare(file)).isSameAs(settings)
    assertThat(configuration.interpreterPath).isEqualTo("/bin/zsh")
    assertThat(configuration.interpreterOptions).isEqualTo("-e")
  }

  @Test
  fun `the editor dialog opens the existing configuration of a file`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(script)!!
    val title = interceptEditorDialog(ok = true)

    assertThat(starter.edit(script)).isTrue()

    assertThat(title.get()).isEqualTo("Edit Run Configuration: 'starter.sh'")
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    assertThat(settings.isTemporary).isTrue()
  }

  @Test
  fun `a file of another language without a shebang opens no editor dialog`(): Unit = timeoutRunBlocking {
    assertThat(starter.edit(textFixture.get())).isFalse()
  }

  @Test
  fun `OK in the editor dialog adds a new command configuration as a saved configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val title = interceptEditorDialog(ok = true)

    starter.editCommand("echo test", directory, "README.md: bash", "bash")

    assertThat(title.get()).isEqualTo("Create Run Configuration: 'README.md: bash'")
    val settings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
    assertThat(settings.isTemporary).isFalse()
    val configuration = settings.configuration as ShRunConfiguration
    assertThat(configuration.isMarkdownCodeBlock).isTrue()
    assertThat(configuration.scriptText).isEqualTo("echo test")
    assertThat(configuration.scriptTextShell).isEqualTo("bash")
    assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory)
    assertThat(runManager.selectedConfiguration).isSameAs(settings)
  }

  @Test
  fun `the editor dialog opens the configuration of an earlier run of a command`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val settings = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    val title = interceptEditorDialog(ok = false)

    starter.editCommand("echo test", directory, "README.md: bash", "bash")

    assertThat(title.get()).isEqualTo("Edit Run Configuration: '${settings.name}'")
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
  }

  /** Answers each editor dialog with [ok] and gives the title of the last dialog. */
  private fun interceptEditorDialog(ok: Boolean): AtomicReference<String> {
    val title = AtomicReference<String>()
    starter.setEditorDialog(disposable) { _, dialogTitle ->
      title.set(dialogTitle)
      ok
    }
    return title
  }

  private suspend fun setText(file: PsiFile, text: String) {
    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(project) {
        val document = file.viewProvider.document!!
        document.setText(text)
        PsiDocumentManager.getInstance(project).commitDocument(document)
      }
    }
  }
}
