// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.BeforeRunTask
import com.intellij.execution.ExecutionBundle
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.RunDialog
import com.intellij.execution.runners.ExecutionUtil
import com.intellij.execution.ui.FrameRunConfigurations
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.sh.parser.ShShebangParserUtil
import com.intellij.sh.psi.ShFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly

internal class ShRunConfigurationStarterImpl(private val project: Project) : ShRunConfigurationStarter {

  /**
   * Serializes configuration lookup, creation, and registration
   * to avoid creating duplicate configurations.
   */
  private val registrationMutex = Mutex()

  /** Opens the editor dialog and returns `true` for the OK button. */
  @Volatile
  private var editorDialog: (RunnerAndConfigurationSettings, @NlsContexts.DialogTitle String) -> Boolean = { settings, title ->
    RunDialog.editConfiguration(project, settings, title)
  }

  override fun canConfigure(file: PsiFile): Boolean = readScriptFile(file) != null

  /**
   * @return true if a run configuration was found or created and its execution
   * was requested, regardless of the execution outcome; false otherwise.
   */
  override suspend fun start(file: PsiFile): Boolean {
    val settings = prepare(file) ?: return false
    run(settings)
    return true
  }

  override suspend fun addCommand(command: String, workingDirectory: String, name: @NlsSafe String, shell: String?, matchesName: Boolean) {
    prepareCommand(command, workingDirectory, name, shell, matchesName)
  }

  /**
   * Finds or creates a run configuration for [file].
   *
   * A shell file runs by its shebang or by the default shell. A file of another language runs by its shebang.
   * A found temporary configuration gets the interpreter of the current shebang, unless the user changed its interpreter.
   * A found saved configuration keeps its interpreter.
   * Newly created configurations are temporary.
   * The configuration is selected according to the run manager's context-selection policy.
   *
   * The read action only reads [file] and finds the configuration.
   * The creation of a configuration and the default shell can call the environment of the project, so they run after the read action.
   */
  internal suspend fun prepare(file: PsiFile): RunnerAndConfigurationSettings? =
    registrationMutex.withLock {
      val settings = findOrCreateScriptFileConfiguration(file, refreshExistingInterpreter = true) ?: return@withLock null
      registerAndSelectIfNeeded(settings)
      settings
    }

  /** The call does not hold [registrationMutex] while the modal dialog is open. */
  override suspend fun edit(file: PsiFile): Boolean {
    val settings = registrationMutex.withLock {
      findOrCreateScriptFileConfiguration(file, refreshExistingInterpreter = false)
    } ?: return false
    editInDialog(settings)
    return true
  }

  /** The call does not hold [registrationMutex] while the modal dialog is open. */
  override suspend fun editCommand(command: String, workingDirectory: String, name: @NlsSafe String, shell: String?) {
    val settings = registrationMutex.withLock { findOrCreateCommandConfiguration(command, workingDirectory, name, shell, matchesName = true) }
    editInDialog(settings)
  }

  /**
   * Opens [settings] in the editor dialog. OK saves a temporary configuration or adds and selects a new one.
   * Cancel discards the changes that the user has not applied. A new configuration that the Apply button registered stays in the list.
   */
  private suspend fun editInDialog(settings: RunnerAndConfigurationSettings) {
    withContext(Dispatchers.EDT) {
      val runManager = RunManager.getInstanceAsync(project)
      val isNew = !runManager.hasSettings(settings)
      val titleKey = if (isNew) "create.run.configuration.for.item.dialog.title" else "edit.run.configuration.for.item.dialog.title"
      val accepted = editorDialog(settings, ExecutionBundle.message(titleKey, settings.name))
      if (accepted) {
        if (settings.isTemporary) {
          runManager.makeStable(settings)
        }
        if (isNew) {
          if (!runManager.hasSettings(settings)) {
            runManager.addConfiguration(settings)
          }
          FrameRunConfigurations.select(project, settings)
        }
      }
    }
  }

  /** A dialog in a headless test is not modal, so a test replaces the editor dialog until [disposable] is disposed. */
  @TestOnly
  internal fun setEditorDialog(disposable: Disposable, dialog: (RunnerAndConfigurationSettings, String) -> Boolean) {
    val previous = editorDialog
    editorDialog = dialog
    Disposer.register(disposable) { editorDialog = previous }
  }

  /**
   * Finds the configuration of [file], or creates one that is not in the run manager yet.
   * The caller holds [registrationMutex].
   */
  private suspend fun findOrCreateScriptFileConfiguration(
    file: PsiFile,
    refreshExistingInterpreter: Boolean,
  ): RunnerAndConfigurationSettings? {
    val (script, existing) = readAction {
      val script = readScriptFile(file) ?: return@readAction null
      val existing = RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance()).firstOrNull {
        val configuration = it.configuration as ShRunConfiguration
        configuration.isExecuteScriptFile && ShRunConfigurationProducer.hasScriptFile(configuration, script.file)
      }
      script to existing
    } ?: return null
    return withContext(Dispatchers.IO) {
      val settings = existing ?: createScriptFileConfiguration(script)
      val configuration = settings.configuration as ShRunConfiguration
      if (existing == null || (refreshExistingInterpreter && settings.isTemporary && configuration.isInterpreterFromFile)) {
        setInterpreter(configuration, script)
      }
      settings
    }
  }

  private fun readScriptFile(file: PsiFile): ScriptFileContext? {
    if (!file.isValid) return null
    val virtualFile = file.virtualFile ?: return null
    if (virtualFile is LightVirtualFile) return null
    val directory = virtualFile.parent ?: return null

    val shebang = when (file) {
      is ShFile -> {
        if (!ShRunConfigurationProducer.isRunnableScriptFile(file)) return null
        ShShebangParserUtil.getShebangExecutable(file)
      }
      else -> ShShebangParserUtil.readShebang(file) ?: return null
    }

    return ScriptFileContext(virtualFile, directory.path, shebang, file is ShFile)
  }

  /** The first call in a project also creates the configuration template. */
  @RequiresBackgroundThread
  private suspend fun createScriptFileConfiguration(script: ScriptFileContext): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstanceAsync(project)
    val settings = runManager.createConfiguration(script.name, ShConfigurationType.getInstance())
    val configuration = settings.configuration as ShRunConfiguration
    configuration.isExecuteScriptFile = true
    configuration.scriptPath = script.path
    configuration.scriptWorkingDirectory = script.directory
    runManager.setUniqueNameIfNeeded(settings)
    return settings
  }

  /**
   * A shell file without a shebang gets the default shell without options. A shell file splits its shebang as the context menu does.
   * A file of another language takes the first word of its shebang as the interpreter and the other words as the options.
   * So `#!/usr/bin/env -S uv run --script` gives `/usr/bin/env` with `-S uv run --script`.
   */
  @RequiresBackgroundThread
  private fun setInterpreter(configuration: ShRunConfiguration, script: ScriptFileContext) {
    val shebang = script.shebang
    val (interpreter, options) = when {
      shebang == null -> getDefaultShellExecutable(project) to ""
      script.isShellFile -> ShShebangParserUtil.parseInterpreterAndOptions(shebang).let { it.first to it.second }
      else -> ShShebangParserUtil.splitAtFirstWhitespace(shebang).let { it.first to it.second }
    }
    configuration.setInterpreterFromFile(interpreter, options)
  }

  /**
   * Finds or creates a command configuration for the given [command], [workingDirectory], [name], and [shell].
   * The [name] is part of the match when [matchesName] is `true`, as [ShRunConfigurationStarter.addCommand] states.
   *
   * A Markdown code block runs its command in the terminal with no environment variables and no before-run tasks.
   * The configuration repeats this run, so a found configuration must have these settings.
   * A new configuration gets them in place of the settings of the configuration template.
   * Newly created configurations are temporary and receive a unique name based on [name].
   * Follows the same selection policy as [prepare].
   *
   * The first configuration of a project also creates the configuration template, which can call the environment of the project.
   * So the lookup and the creation run in [Dispatchers.IO].
   */
  internal suspend fun prepareCommand(
    command: String,
    workingDirectory: String,
    name: @NlsSafe String,
    shell: String?,
    matchesName: Boolean = true,
  ): RunnerAndConfigurationSettings =
    registrationMutex.withLock {
      val settings = findOrCreateCommandConfiguration(command, workingDirectory, name, shell, matchesName)
      registerAndSelectIfNeeded(settings, refreshUsage = true)
      settings
    }

  /**
   * Finds the command configuration of [prepareCommand], or creates one that is not in the run manager yet.
   * The caller holds [registrationMutex].
   */
  private suspend fun findOrCreateCommandConfiguration(
    command: String,
    workingDirectory: String,
    name: @NlsSafe String,
    shell: String?,
    matchesName: Boolean,
  ): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstanceAsync(project)
    val commandShell = shell.orEmpty()
    return withContext(Dispatchers.IO) {
      findMarkdownConfiguration(runManager, name.takeIf { matchesName }, command, workingDirectory, commandShell)
      ?: createMarkdownConfiguration(runManager, name, command, workingDirectory, commandShell)
    }
  }

  /** A [name] of `null` matches each name. Another [name] matches itself and the [name] with a number. */
  private fun findMarkdownConfiguration(
    runManager: RunManager,
    name: String?,
    command: String,
    workingDirectory: String,
    shell: String,
  ): RunnerAndConfigurationSettings? =
    runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).firstOrNull {
      val configuration = it.configuration as ShRunConfiguration
      configuration.isMarkdownCodeBlock &&
      (name == null || it.name == name || RunManager.extractBaseName(it.name) == name) &&
      !configuration.isExecuteScriptFile &&
      configuration.scriptText == command &&
      configuration.scriptTextShell == shell &&
      FileUtil.pathsEqual(configuration.scriptWorkingDirectory, workingDirectory) &&
      runsLikeMarkdownCodeBlock(configuration)
    }

  private fun createMarkdownConfiguration(
    runManager: RunManager,
    name: @NlsSafe String,
    command: String,
    workingDirectory: String,
    shell: String,
  ): RunnerAndConfigurationSettings =
    runManager.createConfiguration(name, ShConfigurationType.getInstance()).also {
      val configuration = it.configuration as ShRunConfiguration
      configuration.isMarkdownCodeBlock = true
      configuration.isExecuteScriptFile = false
      configuration.isExecuteInTerminal = true
      configuration.envData = EnvironmentVariablesData.DEFAULT
      configuration.beforeRunTasks = emptyList<BeforeRunTask<*>>()
      configuration.scriptText = command
      configuration.scriptTextShell = shell
      configuration.scriptWorkingDirectory = workingDirectory
      runManager.setUniqueNameIfNeeded(it)
    }

  private fun runsLikeMarkdownCodeBlock(configuration: ShRunConfiguration): Boolean =
    configuration.isExecuteInTerminal &&
    configuration.envData == EnvironmentVariablesData.DEFAULT &&
    !hasEnabledBeforeRunTask(configuration)

  /** Takes a [RunConfiguration], because [ShRunConfiguration] extends a raw type and gives an untyped task list. */
  private fun hasEnabledBeforeRunTask(configuration: RunConfiguration): Boolean =
    configuration.beforeRunTasks.any { it.isEnabled }

  private suspend fun registerAndSelectIfNeeded(settings: RunnerAndConfigurationSettings, refreshUsage: Boolean = false) {
    withContext(Dispatchers.EDT) {
      val runManager = RunManager.getInstanceAsync(project)
      if (!runManager.hasSettings(settings)) {
        runManager.setTemporaryConfiguration(settings)
      }
      else if (refreshUsage && settings.isTemporary) {
        runManager.refreshUsagesList(settings.configuration)
      }

      if (runManager.shouldSetRunConfigurationFromContext()) {
        FrameRunConfigurations.select(project, settings)
      }
    }
  }

  private suspend fun run(settings: RunnerAndConfigurationSettings) {
    withContext(Dispatchers.EDT) {
      ExecutionUtil.runConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())
    }
  }
}

/**
 * What [ShRunConfigurationStarterImpl.prepare] reads from a script file under the read action.
 * The [shebang] is `null` for a shell file without a shebang.
 */
private class ScriptFileContext(
  val file: VirtualFile,
  val directory: String,
  val shebang: String?,
  val isShellFile: Boolean,
) {
  val path: String = file.path
  val name: @NlsSafe String = file.presentableName
}
