// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.build

import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.gradle.testFramework.util.ExternalSystemExecutionTracer
import com.intellij.gradle.testFramework.util.withThreadDumpEvery
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestObservation.waitForProjectActivity
import org.assertj.core.api.Assertions
import org.jetbrains.plugins.gradle.importing.GradleSettingsImportingTestCase
import kotlin.time.Duration.Companion.minutes

/**
 * @author Vladislav.Soroka
 */
@Deprecated("Use gradleApplicationEnvironmentProviderFixture in a JUnit 6 test")
abstract class GradleApplicationEnvironmentProviderTestCase : GradleSettingsImportingTestCase() {

  override fun setUp() {
    super.setUp()
    currentExternalProjectSettings.delegatedBuild = true
  }

  fun assertAppRunOutput(configurationSettings: RunnerAndConfigurationSettings, vararg checks: String) {
    val output = ExternalSystemExecutionTracer.traceExecutionOutput {
      runAppAndWait(configurationSettings)
    }
    for (check in checks) {
      Assertions.assertThat(output)
        .contains(check)
    }
  }

  private fun runAppAndWait(configurationSettings: RunnerAndConfigurationSettings) {
    val executor = DefaultRunExecutor.getRunExecutorInstance()
    val environment = runWriteActionAndWait {
      ExecutionEnvironmentBuilder.create(executor, configurationSettings)
        .contentToReuse(null)
        .dataContext(null)
        .activeTarget()
        .build()
    }

    withThreadDumpEvery(1.minutes) {
      waitForProjectActivity(myProject) {
        ProgramRunnerUtil.executeConfiguration(environment, false, true)
      }
    }
  }
}