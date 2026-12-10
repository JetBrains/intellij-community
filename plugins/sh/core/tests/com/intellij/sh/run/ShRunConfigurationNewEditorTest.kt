// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.BeforeRunTask
import com.intellij.execution.BeforeRunTaskProvider
import com.intellij.execution.ExecutionBundle
import com.intellij.execution.RunManager
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.configurations.AsyncPathVerdictCache
import com.intellij.execution.configurations.PathVerdictListener
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.platform.productMode.ProductMode
import com.intellij.sh.ShBundle
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val NEW_EDITOR_REGISTRY_KEY = "sh.run.configuration.new.editor"
private const val LIGHT_DIALOG_REGISTRY_KEY = "sh.run.configuration.light.dialog"
private const val LAUNCH_BROWSER_PROVIDER_ID = "LaunchBrowser.Before.Run"
private val LIGHT_PROVIDER_IDS = listOf("RunConfigurationTask", LAUNCH_BROWSER_PROVIDER_ID, "ToolBeforeRunTask", "RemoteToolBeforeRunTask")

@TestApplication
internal class ShRunConfigurationNewEditorTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @TestDisposable
  lateinit var disposable: Disposable

  @TempDir
  lateinit var tempDir: Path

  private val project get() = projectFixture.get()

  @Test
  @RegistryKey(key = NEW_EDITOR_REGISTRY_KEY, value = "true")
  fun `outside the light mode, the registry key turns on the new editor`(): Unit = timeoutRunBlocking {
    setProductMode(ProductMode.MONOLITH, disposable)
    val configuration = createSettings().shConfiguration

    withContext(Dispatchers.EDT) {
      val editor = configuration.configurationEditor
      try {
        assertThat(editor).isInstanceOf(ShRunConfigurationNewEditor::class.java)
      }
      finally {
        Disposer.dispose(editor)
      }
    }
  }

  @Test
  fun `the editor gives the configuration the values that it shows`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.shConfiguration.apply {
      isExecuteScriptFile = true
      scriptPath = "/work/run.sh"
      interpreterPath = "/usr/local/bin/zsh"
      interpreterOptions = "-x"
      scriptOptions = "--fast"
      scriptWorkingDirectory = "/work"
      envData = EnvironmentVariablesData.create(mapOf("MODE" to "test"), false)
      isExecuteInTerminal = false
      isAllowRunningInParallel = true
    }
    source.isActivateToolWindowBeforeRun = false
    source.isFocusToolWindowBeforeRun = true
    source.isEditBeforeRun = true
    val target = createSettings()

    withEditor { editor ->
      reset(editor, source)
      apply(editor, target)
    }

    val configuration = target.shConfiguration
    assertThat(configuration.isExecuteScriptFile).isTrue()
    assertThat(configuration.scriptPath).isEqualTo("/work/run.sh")
    assertThat(configuration.interpreterPath).isEqualTo("/usr/local/bin/zsh")
    assertThat(configuration.interpreterOptions).isEqualTo("-x")
    assertThat(configuration.scriptOptions).isEqualTo("--fast")
    assertThat(configuration.scriptWorkingDirectory).isEqualTo("/work")
    assertThat(configuration.envData).isEqualTo(EnvironmentVariablesData.create(mapOf("MODE" to "test"), false))
    assertThat(configuration.isExecuteInTerminal).isFalse()
    assertThat(configuration.isAllowRunningInParallel).isTrue()
    assertThat(target.isActivateToolWindowBeforeRun).isFalse()
    assertThat(target.isFocusToolWindowBeforeRun).isTrue()
    assertThat(target.isEditBeforeRun).isTrue()
  }

  @Test
  fun `an option that the popup removes gives its default value to the configuration`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.shConfiguration.apply {
      isExecuteScriptFile = true
      scriptPath = "/work/run.sh"
      interpreterPath = "/usr/local/bin/zsh"
      interpreterOptions = "-x"
      scriptOptions = "--fast"
      envData = EnvironmentVariablesData.create(mapOf("MODE" to "test"), true)
    }
    val target = createSettings()

    withEditor { editor ->
      reset(editor, source)
      for (text in listOf(ShBundle.message("sh.run.light.option.interpreter.path"),
                          ShBundle.message("sh.run.light.option.interpreter.options"),
                          ShBundle.message("sh.run.light.option.script.options"),
                          ExecutionBundle.message("environment.variables.fragment.name"))) {
        removeOption(editor, text)
      }
      apply(editor, target)
    }

    val configuration = target.shConfiguration
    assertThat(configuration.interpreterPath).isEmpty()
    assertThat(configuration.interpreterOptions).isEmpty()
    assertThat(configuration.scriptOptions).isEmpty()
    assertThat(configuration.envData).isEqualTo(EnvironmentVariablesData.DEFAULT)
    assertThat(configuration.scriptPath).isEqualTo("/work/run.sh")
  }

  @Test
  fun `a command keeps the interpreter path, the interpreter options and the script options`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.shConfiguration.apply {
      isExecuteScriptFile = false
      scriptText = "echo test"
      interpreterPath = "/usr/local/bin/zsh"
      interpreterOptions = "-x"
      scriptOptions = "--fast"
    }
    val target = createSettings()

    withEditor { editor ->
      reset(editor, source)
      apply(editor, target)
    }

    val configuration = target.shConfiguration
    assertThat(configuration.isExecuteScriptFile).isFalse()
    assertThat(configuration.scriptText).isEqualTo("echo test")
    assertThat(configuration.interpreterPath).isEqualTo("/usr/local/bin/zsh")
    assertThat(configuration.interpreterOptions).isEqualTo("-x")
    assertThat(configuration.scriptOptions).isEqualTo("--fast")
  }

  @Test
  fun `the popup shows the interpreter path between the environment variables and the interpreter options`(): Unit = timeoutRunBlocking {
    val texts = withContext(Dispatchers.EDT) {
      val editor = ShRunConfigurationNewEditor(project)
      try {
        editor.createModifyOptionsGroup().childActionsOrStubs.filterIsInstance<ToggleAction>().map { it.templateText }
      }
      finally {
        Disposer.dispose(editor)
      }
    }

    assertThat(texts).containsSequence(UIUtil.removeMnemonic(ExecutionBundle.message("environment.variables.fragment.name")),
                                       ShBundle.message("sh.run.light.option.interpreter.path"),
                                       ShBundle.message("sh.run.light.option.interpreter.options"))
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `in the light mode, the popup does not mention the Debug tool window`(): Unit = timeoutRunBlocking {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    val actions = popupToggleActions()

    assertThat(actions.map { it.templateText }).contains(ShBundle.message("sh.run.light.option.open.run.tool.window"),
                                                         ShBundle.message("sh.run.light.option.focus.run.tool.window"),
                                                         ShBundle.message("sh.run.light.option.edit.settings"))
    assertThat(actions.flatMap { listOf(it.templateText, it.templatePresentation.description) })
      .noneMatch { it?.contains("debug", ignoreCase = true) == true }
  }

  @Test
  fun `outside the light mode, the popup mentions the Debug tool window`(): Unit = timeoutRunBlocking {
    setProductMode(ProductMode.MONOLITH, disposable)

    assertThat(popupToggleActions().map { it.templateText })
      .contains(UIUtil.removeMnemonic(ExecutionBundle.message("run.configuration.before.run.open.tool.window")))
  }

  private suspend fun popupToggleActions(): List<ToggleAction> = withContext(Dispatchers.EDT) {
    val editor = ShRunConfigurationNewEditor(project)
    try {
      editor.createModifyOptionsGroup().childActionsOrStubs.filterIsInstance<ToggleAction>()
    }
    finally {
      Disposer.dispose(editor)
    }
  }

  @Test
  @DisabledOnOs(OS.WINDOWS, disabledReason = "Each file is executable on Windows")
  fun `a script file that is not executable shows the interpreter path row`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.shConfiguration.apply {
      isExecuteScriptFile = true
      scriptPath = createNotExecutableScript().toString()
      interpreterPath = "/usr/local/bin/zsh"
    }
    val target = createSettings()
    val option = ShBundle.message("sh.run.light.option.interpreter.path")

    withEditor { editor ->
      reset(editor, source)
      removeOption(editor, option)
      apply(editor, target)

      assertThat(isOptionSelected(editor, option)).isTrue()
      apply(editor, target)
    }

    assertThat(target.shConfiguration.interpreterPath).isEmpty()
  }

  @Test
  fun `the editor gives the configuration its before launch tasks`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    val task = createLaunchBrowserTask(source)
    source.configuration.beforeRunTasks = listOf(task)
    val target = createSettings()

    withEditor { editor ->
      reset(editor, source)
      apply(editor, target)
    }

    assertThat(target.configuration.beforeRunTasks).containsExactly(task)
  }

  @Test
  fun `a removed before launch row removes the before launch tasks`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.configuration.beforeRunTasks = listOf(createLaunchBrowserTask(source))
    val target = createSettings()
    target.configuration.beforeRunTasks = listOf(createLaunchBrowserTask(target))

    withEditor { editor ->
      reset(editor, source)
      removeOption(editor, ExecutionBundle.message("run.configuration.before.run.task"))
      apply(editor, target)
    }

    assertThat(target.configuration.beforeRunTasks).isEmpty()
  }

  @Test
  fun `in the light mode, the popup offers only four providers`() {
    val providers = BeforeRunTaskProvider.EP_NAME.getExtensions(project) + OtherBeforeRunTaskProvider()
    val productMode = setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    assertThat(offeredProviderIds(providers))
      .contains("RunConfigurationTask", LAUNCH_BROWSER_PROVIDER_ID, "ToolBeforeRunTask")
      .isSubsetOf(LIGHT_PROVIDER_IDS)

    productMode.currentMode = ProductMode.MONOLITH
    assertThat(offeredProviderIds(providers)).isEqualTo(providers.map { it.id.toString() })
  }

  private fun offeredProviderIds(providers: List<BeforeRunTaskProvider<*>>): List<String> {
    return providers.filter(::isBeforeRunTaskProviderOffered).map { it.id.toString() }
  }

  private fun createLaunchBrowserTask(settings: RunnerAndConfigurationSettingsImpl): BeforeRunTask<*> {
    val provider = BeforeRunTaskProvider.EP_NAME.getExtensions(project).single { it.id.toString() == LAUNCH_BROWSER_PROVIDER_ID }
    return provider.createTask(settings.configuration)!!.apply { isEnabled = true }
  }

  private fun createSettings(): RunnerAndConfigurationSettingsImpl {
    val factory = ShConfigurationType.getInstance().configurationFactories.single()
    return RunManager.getInstance(project).createConfiguration("test", factory) as RunnerAndConfigurationSettingsImpl
  }

  /** Runs [action] on the EDT with a new editor, and disposes the editor after it. The editor is a Swing component. */
  private suspend fun withEditor(action: (ShRunConfigurationNewEditor) -> Unit) {
    withContext(Dispatchers.EDT) {
      val editor = ShRunConfigurationNewEditor(project)
      try {
        action(editor)
      }
      finally {
        Disposer.dispose(editor)
      }
    }
  }

  /** Resets [editor] in the order of the platform: the run settings first, and then the configuration. */
  private fun reset(editor: ShRunConfigurationNewEditor, settings: RunnerAndConfigurationSettingsImpl) {
    editor.resetEditorFrom(settings)
    editor.resetFrom(settings.shConfiguration)
  }

  private fun apply(editor: ShRunConfigurationNewEditor, settings: RunnerAndConfigurationSettingsImpl) {
    editor.applyEditorTo(settings)
    editor.applyTo(settings.shConfiguration)
  }

  /** Clears the item with [text] in the "Modify options" popup of [editor]. */
  private fun removeOption(editor: ShRunConfigurationNewEditor, text: String) {
    val action = findOption(editor, text)
    val event = TestActionEvent.createTestEvent(action)
    assertThat(action.isSelected(event)).describedAs(text).isTrue()
    action.setSelected(event, false)
  }

  private fun isOptionSelected(editor: ShRunConfigurationNewEditor, text: String): Boolean {
    val action = findOption(editor, text)
    return action.isSelected(TestActionEvent.createTestEvent(action))
  }

  private fun findOption(editor: ShRunConfigurationNewEditor, text: String): ToggleAction {
    return editor.createModifyOptionsGroup().childActionsOrStubs
      .filterIsInstance<ToggleAction>()
      .single { it.templateText == UIUtil.removeMnemonic(text) }
  }

  /**
   * Creates a script file that is not executable, and waits until [AsyncPathVerdictCache] knows it.
   * The cache probes a path in the background.
   */
  private suspend fun createNotExecutableScript(): Path {
    val script = Files.createFile(tempDir.resolve("run.sh"))
    val probed = CompletableDeferred<Unit>()
    ApplicationManager.getApplication().messageBus.connect(disposable)
      .subscribe(AsyncPathVerdictCache.VERDICT_TOPIC, PathVerdictListener { if (it == script) probed.complete(Unit) })
    val cache = AsyncPathVerdictCache.getInstance()
    if (cache.getVerdict(script).executable == null) {
      probed.await()
    }
    assertThat(cache.getVerdict(script).executable).isFalse()
    return script
  }

  private val RunnerAndConfigurationSettingsImpl.shConfiguration: ShRunConfiguration
    get() = configuration as ShRunConfiguration
}

/** A provider that the light mode does not offer. */
private class OtherBeforeRunTaskProvider : BeforeRunTaskProvider<BeforeRunTask<*>>() {
  override fun getId(): Key<BeforeRunTask<*>> = OTHER_PROVIDER_ID

  override fun getName(): String = "Other"

  override fun createTask(runConfiguration: RunConfiguration): BeforeRunTask<*>? = null

  override fun executeTask(context: DataContext, configuration: RunConfiguration, environment: ExecutionEnvironment,
                           task: BeforeRunTask<*>): Boolean = true
}

private val OTHER_PROVIDER_ID: Key<BeforeRunTask<*>> = Key.create("OtherBeforeRunTask")
