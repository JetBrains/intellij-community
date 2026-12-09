// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionUtil
import com.intellij.execution.ui.FrameRunConfigurations
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiFile
import com.intellij.sh.parser.ShShebangParserUtil
import com.intellij.sh.psi.ShFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ShRunConfigurationStarterImpl(private val project: Project) : ShRunConfigurationStarter {

  /**
   * Serializes configuration lookup, creation, and registration
   * to avoid creating duplicate configurations.
   */
  private val registrationMutex = Mutex()

  /**
   * @return true if a run configuration was found or created and its execution
   * was requested, regardless of the execution outcome; false otherwise.
   */
  override suspend fun start(file: PsiFile): Boolean {
    val settings = prepare(file) ?: return false
    run(settings)
    return true
  }

  /**
   * Finds or creates a run configuration for [file].
   *
   * A shell file runs by its shebang or by the default shell. A found configuration keeps its interpreter.
   * Newly created configurations are temporary.
   * The configuration is selected according to the run manager's context-selection policy.
   *
   * The read action only reads [file] and finds the configuration.
   * The creation of a configuration and the default shell can call the environment of the project, so they run after the read action.
   */
  internal suspend fun prepare(file: PsiFile): RunnerAndConfigurationSettings? =
    registrationMutex.withLock {
      val script = readAction { readScriptFile(file) } ?: return@withLock null
      val settings = withContext(Dispatchers.IO) {
        script.existing ?: createScriptFileConfiguration(script).also {
          setInterpreter(it.configuration as ShRunConfiguration, script.shebang)
        }
      }

      registerAndSelectIfNeeded(settings)
      settings
    }

  private fun readScriptFile(file: PsiFile): ScriptFileContext? {
    if (!file.isValid) return null
    if (file !is ShFile || !ShRunConfigurationProducer.isRunnableScriptFile(file)) return null
    val shebang = ShShebangParserUtil.getShebangExecutable(file)

    val virtualFile = file.virtualFile ?: return null
    if (virtualFile is LightVirtualFile) return null
    val directory = virtualFile.parent ?: return null

    val existing = RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance()).firstOrNull {
      val configuration = it.configuration as ShRunConfiguration
      configuration.isExecuteScriptFile && ShRunConfigurationProducer.hasScriptFile(configuration, virtualFile)
    }
    return ScriptFileContext(virtualFile.path, directory.path, virtualFile.presentableName, shebang, existing)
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

  /** A `null` [shebang] gives the default shell without options. */
  @RequiresBackgroundThread
  private fun setInterpreter(configuration: ShRunConfiguration, shebang: String?) {
    if (shebang == null) {
      configuration.interpreterPath = getDefaultShell(project)
      configuration.interpreterOptions = ""
      return
    }
    val interpreterAndOptions = ShShebangParserUtil.parseInterpreterAndOptions(shebang)
    configuration.interpreterPath = interpreterAndOptions.first
    configuration.interpreterOptions = interpreterAndOptions.second
  }

  private suspend fun registerAndSelectIfNeeded(settings: RunnerAndConfigurationSettings) {
    withContext(Dispatchers.EDT) {
      val runManager = RunManager.getInstanceAsync(project)
      if (!runManager.hasSettings(settings)) {
        runManager.setTemporaryConfiguration(settings)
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
  val path: String,
  val directory: String,
  val name: @NlsSafe String,
  val shebang: String?,
  val existing: RunnerAndConfigurationSettings?,
)