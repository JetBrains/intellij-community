// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.project

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
class GradleTasksIndicesTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }
  private val indices by importingFixture.gradleTasksIndicesFixture()

  @Test
  fun `test test tasks matching`(): Unit = with(indices) {
    importing.importProject {
      withTask("myTask")
      withTask("myTask1")
      withTask("myTask2")
    }

    findTasks("Task").assertTasks()
    findTasks(":Task").assertTasks()
    findTasks("my").assertTasks(":myTask", ":myTask1", ":myTask2")
    findTasks(":my").assertTasks(":myTask", ":myTask1", ":myTask2")
    findTasks("myTask").assertTasks(":myTask")
    findTasks(":myTask").assertTasks(":myTask")
    findTasks("myTask1").assertTasks(":myTask1")
    findTasks(":myTask1").assertTasks(":myTask1")
    findTasks("myTask2").assertTasks(":myTask2")
    findTasks(":myTask2").assertTasks(":myTask2")
  }

  @Test
  fun `test task finding`(): Unit = with(indices) {
    importing.createBuildFile { withJavaPlugin() }
    importing.createSettingsFile {
      include("module")
      include("module:sub-module")
      includeBuild("composite")
      includeBuild("../composite-flat")
    }
    importing.createBuildFile("module") { withJavaPlugin() }
    importing.createBuildFile("module/sub-module") { withJavaPlugin() }
    importing.createBuildFile("composite") { withJavaPlugin() }
    importing.createBuildFile("composite/module") { withJavaPlugin() }
    importing.createSettingsFile("composite") { include("module") }
    importing.createBuildFile("../composite-flat") { withJavaPlugin() }
    importing.createBuildFile("../composite-flat/module") { withJavaPlugin() }
    importing.createSettingsFile("../composite-flat") { include("module") }
    importing.importProject()

    findTasks("test").assertTasks(":test", ":module:test", ":module:sub-module:test")
    findTasks(":test").assertTasks(":test")
    findTasks("module:test").assertTasks(":module:test")
    findTasks(":module:test").assertTasks(":module:test")
    findTasks("sub-module:test").assertTasks()
    findTasks(":sub-module:test").assertTasks()
    findTasks("module:sub-module:test").assertTasks(":module:sub-module:test")
    findTasks(":module:sub-module:test").assertTasks(":module:sub-module:test")
    findTasks("test", modulePath = "module").assertTasks(":module:test", ":module:sub-module:test")
    findTasks(":test", modulePath = "module").assertTasks(":test")
    findTasks("megalodon:test", modulePath = "module").assertTasks()
    findTasks("sub-module:test", modulePath = "module").assertTasks(":module:sub-module:test")
    findTasks(":sub-module:test", modulePath = "module").assertTasks()
    findTasks("module:sub-module:test", modulePath = "module").assertTasks()
    findTasks(":module:sub-module:test", modulePath = "module").assertTasks(":module:sub-module:test")
    findTasks("test", modulePath = "module/sub-module").assertTasks(":module:sub-module:test")
    findTasks(":test", modulePath = "module/sub-module").assertTasks(":test")
    findTasks("megalodon:test", modulePath = "module/sub-module").assertTasks()
    findTasks("sub-module:test", modulePath = "module/sub-module").assertTasks()
    findTasks(":sub-module:test", modulePath = "module/sub-module").assertTasks()
    findTasks("module:sub-module:test", modulePath = "module/sub-module").assertTasks()
    findTasks(":module:sub-module:test", modulePath = "module/sub-module").assertTasks(":module:sub-module:test")

    findTasks("composite:test").assertTasks()
    findTasks(":composite:test").assertTasks(":composite:test")
    findTasks("composite:module:test").assertTasks()
    findTasks(":composite:module:test").assertTasks(":composite:module:test")
    findTasks("test", modulePath = "composite").assertTasks(":composite:test", ":composite:module:test")
    findTasks(":test", modulePath = "composite").assertTasks(":composite:test")
    findTasks("composite:test", modulePath = "composite").assertTasks()
    findTasks(":composite:test", modulePath = "composite").assertTasks()
    findTasks("module:test", modulePath = "composite").assertTasks(":composite:module:test")
    findTasks(":module:test", modulePath = "composite").assertTasks(":composite:module:test")
    findTasks("composite-flat:test", modulePath = "composite").assertTasks()
    findTasks(":composite-flat:test", modulePath = "composite").assertTasks(":composite-flat:test")
    findTasks("composite-flat:module:test", modulePath = "composite").assertTasks()
    findTasks(":composite-flat:module:test", modulePath = "composite").assertTasks(":composite-flat:module:test")
    findTasks("test", modulePath = "composite/module").assertTasks(":composite:module:test")
    findTasks(":test", modulePath = "composite/module").assertTasks(":composite:test")
    findTasks("module:test", modulePath = "composite/module").assertTasks()
    findTasks(":module:test", modulePath = "composite/module").assertTasks(":composite:module:test")
    findTasks("composite-flat:test", modulePath = "composite/module").assertTasks()
    findTasks(":composite-flat:test", modulePath = "composite/module").assertTasks(":composite-flat:test")
    findTasks("composite-flat:module:test", modulePath = "composite/module").assertTasks()
    findTasks(":composite-flat:module:test", modulePath = "composite/module").assertTasks(":composite-flat:module:test")

    findTasks("composite-flat:test").assertTasks()
    findTasks(":composite-flat:test").assertTasks(":composite-flat:test")
    findTasks("composite-flat:module:test").assertTasks()
    findTasks(":composite-flat:module:test").assertTasks(":composite-flat:module:test")
    findTasks("test", modulePath = "../composite-flat").assertTasks(":composite-flat:test", ":composite-flat:module:test")
    findTasks(":test", modulePath = "../composite-flat").assertTasks(":composite-flat:test")
    findTasks("module:test", modulePath = "../composite-flat").assertTasks(":composite-flat:module:test")
    findTasks(":module:test", modulePath = "../composite-flat").assertTasks(":composite-flat:module:test")
    findTasks("composite-flat:test", modulePath = "../composite-flat").assertTasks()
    findTasks(":composite-flat:test", modulePath = "../composite-flat").assertTasks()
    findTasks("composite-flat:module:test", modulePath = "../composite-flat").assertTasks()
    findTasks(":composite-flat:module:test", modulePath = "../composite-flat").assertTasks()
  }
}