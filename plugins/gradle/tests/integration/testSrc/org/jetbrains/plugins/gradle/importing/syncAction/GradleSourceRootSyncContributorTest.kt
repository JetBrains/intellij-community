// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing.syncAction

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.use
import com.intellij.platform.externalSystem.testFramework.utils.module.assertNoSourceRoots
import com.intellij.platform.externalSystem.testFramework.utils.module.assertSourceRoots
import com.intellij.platform.testFramework.assertion.listenerAssertion.ListenerAssertion
import com.intellij.platform.testFramework.assertion.moduleAssertion.ContentRootAssertions.assertContentRoots
import com.intellij.platform.testFramework.assertion.moduleAssertion.ModuleAssertions.assertModules
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncPhase
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleSourceRootSyncContributorTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun `test source root creation in the multi-module Gradle project`() {

    val projectRoot = importing.projectRoot.toNioPath()

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.SOURCE_SET_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(importing.project, "project", "project.main", "project.test")

          assertContentRoots(importing.project, "project", projectRoot)
          assertNoSourceRoots(importing.project, "project")

          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
          assertSourceRoots(importing.project, "project.main") {
            sourceRoots(ExternalSystemSourceType.SOURCE, projectRoot.resolve("src/main/java"))
            sourceRoots(ExternalSystemSourceType.RESOURCE, projectRoot.resolve("src/main/resources"))
          }

          assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
          assertSourceRoots(importing.project, "project.test") {
            sourceRoots(ExternalSystemSourceType.TEST, projectRoot.resolve("src/test/java"))
            sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, projectRoot.resolve("src/test/resources"))
          }
        }
      }

      importing.createProjectSubDir("src/main/java")
      importing.createProjectSubDir("src/main/resources")
      importing.createProjectSubDir("src/test/java")
      importing.createProjectSubDir("src/test/resources")
      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createBuildFile {
        withJavaPlugin()
      }

      importing.importProject()

      assertModules(importing.project, "project", "project.main", "project.test")

      assertContentRoots(importing.project, "project", projectRoot)
      assertNoSourceRoots(importing.project, "project")

      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertSourceRoots(importing.project, "project.main") {
        sourceRoots(ExternalSystemSourceType.SOURCE, projectRoot.resolve("src/main/java"))
        sourceRoots(ExternalSystemSourceType.RESOURCE, projectRoot.resolve("src/main/resources"))
      }

      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertSourceRoots(importing.project, "project.test") {
        sourceRoots(ExternalSystemSourceType.TEST, projectRoot.resolve("src/test/java"))
        sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, projectRoot.resolve("src/test/resources"))
      }

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once."
      }
    }

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.SOURCE_SET_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(
            importing.project,
            "project", "project.main", "project.test",
            "project.module", "project.module.main", "project.module.test"
          )

          assertContentRoots(importing.project, "project", projectRoot)
          assertNoSourceRoots(importing.project, "project")

          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
          assertSourceRoots(importing.project, "project.main") {
            sourceRoots(ExternalSystemSourceType.SOURCE, projectRoot.resolve("src/main/java"))
            sourceRoots(ExternalSystemSourceType.RESOURCE, projectRoot.resolve("src/main/resources"))
          }

          assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
          assertSourceRoots(importing.project, "project.test") {
            sourceRoots(ExternalSystemSourceType.TEST, projectRoot.resolve("src/test/java"))
            sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, projectRoot.resolve("src/test/resources"))
          }

          assertContentRoots(importing.project, "project.module", projectRoot.resolve("module"))
          assertNoSourceRoots(importing.project, "project.module")

          assertContentRoots(importing.project, "project.module.main", projectRoot.resolve("module/src/main"))
          assertSourceRoots(importing.project, "project.module.main") {
            sourceRoots(ExternalSystemSourceType.SOURCE, projectRoot.resolve("module/src/main/java"))
            sourceRoots(ExternalSystemSourceType.RESOURCE, projectRoot.resolve("module/src/main/resources"))
          }

          assertContentRoots(importing.project, "project.module.test", projectRoot.resolve("module/src/test"))
          assertSourceRoots(importing.project, "project.module.test") {
            sourceRoots(ExternalSystemSourceType.TEST, projectRoot.resolve("module/src/test/java"))
            sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, projectRoot.resolve("module/src/test/resources"))
          }
        }
      }

      importing.createProjectSubDir("src/main/java")
      importing.createProjectSubDir("src/main/resources")
      importing.createProjectSubDir("src/test/java")
      importing.createProjectSubDir("src/test/resources")
      importing.createProjectSubDir("module/src/main/java")
      importing.createProjectSubDir("module/src/main/resources")
      importing.createProjectSubDir("module/src/test/java")
      importing.createProjectSubDir("module/src/test/resources")
      importing.createSettingsFile {
        setProjectName("project")
        include("module")
      }
      importing.createBuildFile {
        withJavaPlugin()
      }
      importing.createBuildFile("module") {
        withJavaPlugin()
      }

      importing.importProject()

      assertModules(
        importing.project,
        "project", "project.main", "project.test",
        "project.module", "project.module.main", "project.module.test"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertNoSourceRoots(importing.project, "project")

      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertSourceRoots(importing.project, "project.main") {
        sourceRoots(ExternalSystemSourceType.SOURCE, projectRoot.resolve("src/main/java"))
        sourceRoots(ExternalSystemSourceType.RESOURCE, projectRoot.resolve("src/main/resources"))
      }

      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertSourceRoots(importing.project, "project.test") {
        sourceRoots(ExternalSystemSourceType.TEST, projectRoot.resolve("src/test/java"))
        sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, projectRoot.resolve("src/test/resources"))
      }

      assertContentRoots(importing.project, "project.module", projectRoot.resolve("module"))
      assertNoSourceRoots(importing.project, "project.module")

      assertContentRoots(importing.project, "project.module.main", projectRoot.resolve("module/src/main"))
      assertSourceRoots(importing.project, "project.module.main") {
        sourceRoots(ExternalSystemSourceType.SOURCE, projectRoot.resolve("module/src/main/java"))
        sourceRoots(ExternalSystemSourceType.RESOURCE, projectRoot.resolve("module/src/main/resources"))
      }

      assertContentRoots(importing.project, "project.module.test", projectRoot.resolve("module/src/test"))
      assertSourceRoots(importing.project, "project.module.test") {
        sourceRoots(ExternalSystemSourceType.TEST, projectRoot.resolve("module/src/test/java"))
        sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, projectRoot.resolve("module/src/test/resources"))
      }

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once."
      }
    }
  }
}