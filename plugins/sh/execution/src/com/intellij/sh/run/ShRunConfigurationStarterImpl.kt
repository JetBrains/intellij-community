// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionUtil
import com.intellij.execution.ui.FrameRunConfigurations
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ShRunConfigurationStarterImpl(private val project: Project) : ShRunConfigurationStarter {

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
   * Uses the standard context configuration. Newly created configurations are temporary.
   * The configuration is selected according to the run manager's context-selection policy.
   */
  internal suspend fun prepare(file: PsiFile): RunnerAndConfigurationSettings? {
    val settings = readAction {
      if (!file.isValid) return@readAction null

      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      val producer = RunConfigurationProducer.getInstance(ShRunConfigurationProducer::class.java)
      producer.findOrCreateConfigurationFromContext(context)?.configurationSettings
    } ?: return null

    registerAndSelectIfNeeded(settings)
    return settings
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