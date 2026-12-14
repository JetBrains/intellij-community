// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleApplicationEnvironmentProviderFixtures")

package org.jetbrains.plugins.gradle.execution.build

import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.gradle.testFramework.util.ExternalSystemExecutionTracer
import com.intellij.gradle.testFramework.util.withThreadDumpEvery
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestObservation.waitForProjectActivity
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.assertj.core.api.Assertions
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.importing.GradleSettingsImportingTestFixture
import kotlin.time.Duration.Companion.minutes

/**
 * Adds the setup and the helper of the JUnit 4 `GradleApplicationEnvironmentProviderTestCase` on top of the settings fixture:
 * Gradle builds the project.
 *
 * ```
 * private val importingFixture = gradleImportingFixture(gradleVersion, GradleSettingsImportingTestFixture.IMPORTING_OPTIONS)
 * private val settingsFixture = importingFixture.gradleSettingsImportingFixture()
 * private val appFixture = settingsFixture.gradleApplicationEnvironmentProviderFixture()
 * ```
 */
@TestOnly
fun TestFixture<GradleSettingsImportingTestFixture>.gradleApplicationEnvironmentProviderFixture(): TestFixture<GradleApplicationEnvironmentProviderTestFixture> =
  testFixture("gradleApplicationEnvironmentProviderFixture") {
    val settings = this@gradleApplicationEnvironmentProviderFixture.init()
    settings.importing.currentExternalProjectSettings.delegatedBuild = true
    initialized(GradleApplicationEnvironmentProviderTestFixture(settings.importing)) { }
  }

/**
 * Replaces the members of `GradleApplicationEnvironmentProviderTestCase`.
 */
class GradleApplicationEnvironmentProviderTestFixture internal constructor(val importing: GradleImportingTestFixture) {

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
      waitForProjectActivity(importing.project) {
        ProgramRunnerUtil.executeConfiguration(environment, false, true)
      }
    }
  }
}
