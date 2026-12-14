// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType.EXECUTE_TASK
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.gradle.tooling.GradleConnector
import org.gradle.tooling.ProjectConnection
import org.jetbrains.plugins.gradle.service.execution.GradleExecutionContextImpl
import org.jetbrains.plugins.gradle.service.execution.GradleExecutionHelper
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

/** It is sufficient to run the test against a single Gradle version. */
@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
class GradleConnectorServiceIntegrationTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }

  @Test
  fun `test connection reuse`() {
    importing.createSettingsFile(importing.including("child"))
    importing.importProject("")

    val projectPath = importing.projectPath
    val projectConnection = requestConnection(projectPath, getExecutionSettings(projectPath))
    assertThatThrownBy {
      projectConnection.close()
    }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("This connection should not be closed explicitly.")

    val childProjectPath = importing.path("child")
    assertThat(projectConnection)
      .isEqualTo(requestConnection(projectPath, getExecutionSettings(projectPath)))
      .isEqualTo(requestConnection(projectPath, getExecutionSettings(childProjectPath)))

    val childProjectConnection = requestConnection(childProjectPath, getExecutionSettings(projectPath))
    assertThat(childProjectConnection)
      .isNotEqualTo(projectConnection)
      .isEqualTo(requestConnection(childProjectPath, getExecutionSettings(projectPath)))
      .isEqualTo(requestConnection(childProjectPath, getExecutionSettings(childProjectPath)))
  }

  private fun getExecutionSettings(projectPath: String): GradleExecutionSettings = runBlocking {
    ExternalSystemApiUtil.getExecutionSettings(importing.project, projectPath, importing.externalSystemId)
  }

  private fun requestConnection(projectPath: String, executionSettings: GradleExecutionSettings): ProjectConnection {
    val context = GradleExecutionContextImpl(
      projectPath = projectPath,
      taskId = ExternalSystemTaskId.create(importing.externalSystemId, EXECUTE_TASK, importing.project),
      settings = executionSettings,
      listener = ExternalSystemTaskNotificationListener.NULL_OBJECT,
      cancellationToken = GradleConnector.newCancellationTokenSource().token()
    )
    return GradleExecutionHelper.execute(context) { it }
  }
}