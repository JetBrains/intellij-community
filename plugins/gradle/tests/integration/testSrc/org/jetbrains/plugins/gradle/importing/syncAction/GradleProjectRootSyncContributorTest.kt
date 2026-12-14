// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing.syncAction

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.getResolvedPath
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.use
import com.intellij.platform.testFramework.assertion.listenerAssertion.ListenerAssertion
import com.intellij.platform.testFramework.assertion.moduleAssertion.ContentRootAssertions.assertContentRoots
import com.intellij.platform.testFramework.assertion.moduleAssertion.ModuleAssertions.assertModules
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncPhase
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleProjectRootSyncContributorTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun `test project root creation in the simple Gradle project`() {
    val projectRoot = importing.projectRoot.toNioPath()
    val linkedProjectRoot = projectRoot.getResolvedPath("../linked-project")

    Disposer.newDisposable().use { disposable ->

      val projectRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.INITIAL_PHASE, disposable) {
        projectRootContributorAssertion.trace {
          assertModules(importing.project, "project")
          assertContentRoots(importing.project, "project", projectRoot)
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createBuildFile {
        withJavaPlugin()
      }

      val settings = GradleSettings.getInstance(importing.project)
      val projectSettings = GradleProjectSettings(projectRoot.toCanonicalPath())
      settings.linkProject(projectSettings)

      ExternalSystemUtil.refreshProject(projectRoot.toCanonicalPath(), importing.createImportSpec())

      assertModules(importing.project, "project", "project.main", "project.test")
      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))

      projectRootContributorAssertion.assertListenerFailures()
      projectRootContributorAssertion.assertListenerState(1) {
        "The project info resolution should be started only once."
      }
    }

    Disposer.newDisposable().use { disposable ->

      val projectRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.INITIAL_PHASE, disposable) {
        projectRootContributorAssertion.trace {
          assertModules(importing.project, "project", "project.main", "project.test", "linked-project")
          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
          assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
          assertContentRoots(importing.project, "linked-project", linkedProjectRoot)
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createBuildFile {
        withJavaPlugin()
      }
      importing.createSettingsFile("../linked-project") {
        setProjectName("linked-project")
      }
      importing.createBuildFile("../linked-project") {
        withJavaPlugin()
      }
      importing.createGradleWrapper("../linked-project")

      val settings = GradleSettings.getInstance(importing.project)
      val projectSettings = GradleProjectSettings(linkedProjectRoot.toCanonicalPath())
      settings.linkProject(projectSettings)

      ExternalSystemUtil.refreshProject(linkedProjectRoot.toCanonicalPath(), importing.createImportSpec())

      assertModules(
        importing.project,
        "project", "project.main", "project.test",
        "linked-project", "linked-project.main", "linked-project.test"
      )
      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertContentRoots(importing.project, "linked-project", linkedProjectRoot)
      assertContentRoots(importing.project, "linked-project.main", linkedProjectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "linked-project.test", linkedProjectRoot.resolve("src/test"))

      projectRootContributorAssertion.assertListenerFailures()
      projectRootContributorAssertion.assertListenerState(1) {
        "The project info resolution should be started only once."
      }
    }
  }
}