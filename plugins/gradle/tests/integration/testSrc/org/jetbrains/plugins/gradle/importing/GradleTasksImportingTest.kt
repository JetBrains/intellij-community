// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.model.task.TaskData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.util.GradleConstants.SYSTEM_ID
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleTasksImportingTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion)
  private val importing by importingFixture
  private val buildView by importingFixture.gradleBuildViewFixture()

  @Test
  fun `test basic tasks importing`() {
    importing.createSettingsFile("include 'subproject'")
    importing.createBuildFile("subproject") {
      // do not apply any plugins
    }
    importing.importProject()
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }

    assertThat(findTasks(importing.projectPath).map { it.name })
      .contains("help", "init", "wrapper", "projects", "tasks", "properties")

    assertThat(findTasks(importing.path("subproject")).map { it.name })
      .contains(":subproject:help", ":subproject:projects", ":subproject:tasks", ":subproject:properties")
  }

  @Test
  fun `test task configuration failure doesn't break tasks importing`() {
    importing.createSettingsFile("include 'project1', 'project2'")
    importing.createProjectSubFile("project1/build.gradle", """
      tasks.register('badTask') {
        throw new RuntimeException()
      }
    """.trimIndent())
    importing.createBuildFile("project2") {
      // do not apply any plugins
    }
    importing.importProject()
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }

    assertThat(findTasks(importing.projectPath)).isNotEmpty
    assertThat(findTasks(importing.path("project1"))).isNotEmpty
    assertThat(findTasks(importing.path("project2"))).isNotEmpty
  }

  private fun findTasks(projectPath: String): Collection<TaskData> {
    return ExternalSystemApiUtil.findProjectTasks(importing.project, SYSTEM_ID, projectPath)
  }
}