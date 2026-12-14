// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

/**
 * The `-b` (`--build-file`) command line option was removed in Gradle 8.0 and is deprecated since 7.3,
 * so the test is run against the latest Gradle version which still supports it.
 */
private const val GRADLE_VERSION_WITH_BUILD_FILE_OPTION = "7.0.2"

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(GRADLE_VERSION_WITH_BUILD_FILE_OPTION)
class GradleTasksExecutionWithBuildFileTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }
  private val importing by importingFixture
  private val tasksExecution by importingFixture.gradleTasksExecutionFixture()

  @Test
  fun `run task with specified build file test`() {
    importing.createProjectSubFile("build.gradle", """
      task myTask() { doLast { print 'Hi!' } }
      """.trimIndent())
    importing.createProjectSubFile("build007.gradle", """
      task anotherTask() { doLast { print 'Hi, James!' } }
      """.trimIndent())

    assertThat(tasksExecution.runTaskAndGetErrorOutput(importing.projectPath, "myTask")).isEmpty()
    assertThat(tasksExecution.runTaskAndGetErrorOutput("${importing.projectPath}/build.gradle", "myTask")).isEmpty()
    assertThat(tasksExecution.runTaskAndGetErrorOutput(importing.projectPath, "anotherTask")).contains("Task 'anotherTask' not found in root project 'project'.")
    assertThat(tasksExecution.runTaskAndGetErrorOutput("${importing.projectPath}/build007.gradle", "anotherTask")).isEmpty()
    assertThat(tasksExecution.runTaskAndGetErrorOutput("${importing.projectPath}/build007.gradle", "myTask")).contains(
      "Task 'myTask' not found in root project 'project'.")

    assertThat(tasksExecution.runTaskAndGetErrorOutput("${importing.projectPath}/build.gradle", "myTask", "-b foo")).contains("The specified build file",
                                                                                                   "foo' does not exist.")
  }
}
