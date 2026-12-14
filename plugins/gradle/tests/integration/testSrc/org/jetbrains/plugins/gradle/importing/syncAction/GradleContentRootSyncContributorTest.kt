// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing.syncAction

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.getResolvedPath
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.use
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.externalSystem.impl.workspaceModel.ExternalProjectEntity
import com.intellij.platform.externalSystem.impl.workspaceModel.ExternalProjectEntityId
import com.intellij.platform.testFramework.assertion.WorkspaceAssertions.assertEntities
import com.intellij.platform.testFramework.assertion.listenerAssertion.ListenerAssertion
import com.intellij.platform.testFramework.assertion.moduleAssertion.ContentRootAssertions.assertContentRoots
import com.intellij.platform.testFramework.assertion.moduleAssertion.ModuleAssertions.assertModules
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntityId
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntityId
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncPhase
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.testFramework.assertions.assertGradleBuildEntity
import org.jetbrains.plugins.gradle.testFramework.assertions.assertGradleProjectEntity
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.invariantSeparatorsPathString

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleContentRootSyncContributorTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun `test workspace entities creation in the multi-module Gradle project`() {

    val projectRoot = importing.projectRoot.toNioPath()

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)
    val rootProjectId = GradleProjectEntityId(rootBuildId, ":")

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.PROJECT_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(importing.project, "project")

          assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId)

          assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = rootBuildUrl,
            buildId = rootBuildId, path = ":",
            linkedProjectId = "project", identityPath = ":",
            moduleName = "project"
          )

          assertContentRoots(importing.project, "project", projectRoot)
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createBuildFile {
        withJavaPlugin()
      }

      importing.importProject()

      assertModules(importing.project, "project", "project.main", "project.test")

      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once."
      }
    }

    val rootSubprojectUrl = rootBuildUrl.append("module")
    val rootSubprojectId = GradleProjectEntityId(rootBuildId, ":module")

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.PROJECT_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(importing.project, "project", "project.main", "project.test", "project.module")

          assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId, rootSubprojectId)

          assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId, rootSubprojectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = rootBuildUrl,
            buildId = rootBuildId, path = ":",
            linkedProjectId = "project", identityPath = ":",
            moduleName = "project"
          )
          assertGradleProjectEntity(
            importing.project, projectUrl = rootSubprojectUrl,
            buildId = rootBuildId, path = ":module",
            linkedProjectId = ":module", identityPath = ":module",
            moduleName = "project.module"
          )

          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
          assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
          assertContentRoots(importing.project, "project.module", projectRoot.resolve("module"))
        }
      }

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

      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId, rootSubprojectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId, rootSubprojectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )
      assertGradleProjectEntity(
        importing.project, projectUrl = rootSubprojectUrl,
        buildId = rootBuildId, path = ":module",
        linkedProjectId = ":module", identityPath = ":module",
        moduleName = "project.module"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertContentRoots(importing.project, "project.module", projectRoot.resolve("module"))
      assertContentRoots(importing.project, "project.module.main", projectRoot.resolve("module/src/main"))
      assertContentRoots(importing.project, "project.module.test", projectRoot.resolve("module/src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once."
      }
    }
  }

  @Test
  fun `test workspace entities creation in the Gradle project with included build`() {

    val projectRoot = importing.projectRoot.toNioPath()

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)
    val rootProjectId = GradleProjectEntityId(rootBuildId, ":")

    val firstIncludedBuildUrl = rootBuildUrl.parent!!.append("includedProject1")
    val firstIncludedBuildId = GradleBuildEntityId(externalProjectId, firstIncludedBuildUrl)
    val firstIncludedProjectId = GradleProjectEntityId(firstIncludedBuildId, ":includedProject1")

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.PROJECT_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(importing.project, "project", "includedProject1")

          assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId, firstIncludedBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId, firstIncludedProjectId)

          assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = rootBuildUrl,
            buildId = rootBuildId, path = ":",
            linkedProjectId = "project", identityPath = ":",
            moduleName = "project"
          )

          assertGradleBuildEntity(importing.project, firstIncludedBuildUrl, externalProjectId, listOf(firstIncludedProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = firstIncludedBuildUrl,
            buildId = firstIncludedBuildId, path = ":",
            linkedProjectId = ":includedProject1", identityPath = ":includedProject1",
            moduleName = "includedProject1"
          )

          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "includedProject1", projectRoot.resolve("../includedProject1"))
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
        includeBuild("../includedProject1")
      }
      importing.createBuildFile {
        withJavaPlugin()
      }
      importing.createSettingsFile("../includedProject1") {
        setProjectName("includedProject1")
      }
      importing.createBuildFile("../includedProject1") {
        withJavaPlugin()
      }

      importing.importProject()

      assertModules(
        importing.project,
        "project", "project.main", "project.test",
        "includedProject1", "includedProject1.main", "includedProject1.test",
      )

      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId, firstIncludedBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId, firstIncludedProjectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )

      assertGradleBuildEntity(importing.project, firstIncludedBuildUrl, externalProjectId, listOf(firstIncludedProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = firstIncludedBuildUrl,
        buildId = firstIncludedBuildId, path = ":",
        linkedProjectId = ":includedProject1", identityPath = ":includedProject1",
        moduleName = "includedProject1"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertContentRoots(importing.project, "includedProject1", projectRoot.resolve("../includedProject1"))
      assertContentRoots(importing.project, "includedProject1.main", projectRoot.resolve("../includedProject1/src/main"))
      assertContentRoots(importing.project, "includedProject1.test", projectRoot.resolve("../includedProject1/src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once"
      }
    }

    val secondIncludedBuildUrl = rootBuildUrl.parent!!.append("includedProject2")
    val secondIncludedBuildId = GradleBuildEntityId(externalProjectId, secondIncludedBuildUrl)
    val secondIncludedProjectId = GradleProjectEntityId(secondIncludedBuildId, ":includedProject2")

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.PROJECT_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(
            importing.project,
            "project", "project.main", "project.test",
            "includedProject1", "includedProject1.main", "includedProject1.test",
            "includedProject2"
          )

          assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId, firstIncludedBuildId, secondIncludedBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId, firstIncludedProjectId, secondIncludedProjectId)

          assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = rootBuildUrl,
            buildId = rootBuildId, path = ":",
            linkedProjectId = "project", identityPath = ":",
            moduleName = "project"
          )

          assertGradleBuildEntity(importing.project, firstIncludedBuildUrl, externalProjectId, listOf(firstIncludedProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = firstIncludedBuildUrl,
            buildId = firstIncludedBuildId, path = ":",
            linkedProjectId = ":includedProject1", identityPath = ":includedProject1",
            moduleName = "includedProject1"
          )

          assertGradleBuildEntity(importing.project, secondIncludedBuildUrl, externalProjectId, listOf(secondIncludedProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = secondIncludedBuildUrl,
            buildId = secondIncludedBuildId, path = ":",
            linkedProjectId = ":includedProject2", identityPath = ":includedProject2",
            moduleName = "includedProject2"
          )

          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
          assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
          assertContentRoots(importing.project, "includedProject1", projectRoot.resolve("../includedProject1"))
          assertContentRoots(importing.project, "includedProject1.main", projectRoot.resolve("../includedProject1/src/main"))
          assertContentRoots(importing.project, "includedProject1.test", projectRoot.resolve("../includedProject1/src/test"))
          assertContentRoots(importing.project, "includedProject2", projectRoot.resolve("../includedProject2"))
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
        includeBuild("../includedProject1")
        includeBuild("../includedProject2")
      }
      importing.createBuildFile {
        withJavaPlugin()
      }
      importing.createSettingsFile("../includedProject1") {
        setProjectName("includedProject1")
      }
      importing.createBuildFile("../includedProject1") {
        withJavaPlugin()
      }
      importing.createSettingsFile("../includedProject2") {
        setProjectName("includedProject2")
      }
      importing.createBuildFile("../includedProject2") {
        withJavaPlugin()
      }

      importing.importProject()

      assertModules(
        importing.project,
        "project", "project.main", "project.test",
        "includedProject1", "includedProject1.main", "includedProject1.test",
        "includedProject2", "includedProject2.main", "includedProject2.test",
      )

      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId, firstIncludedBuildId, secondIncludedBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId, firstIncludedProjectId, secondIncludedProjectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )

      assertGradleBuildEntity(importing.project, firstIncludedBuildUrl, externalProjectId, listOf(firstIncludedProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = firstIncludedBuildUrl,
        buildId = firstIncludedBuildId, path = ":",
        linkedProjectId = ":includedProject1", identityPath = ":includedProject1",
        moduleName = "includedProject1"
      )

      assertGradleBuildEntity(importing.project, secondIncludedBuildUrl, externalProjectId, listOf(secondIncludedProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = secondIncludedBuildUrl,
        buildId = secondIncludedBuildId, path = ":",
        linkedProjectId = ":includedProject2", identityPath = ":includedProject2",
        moduleName = "includedProject2"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertContentRoots(importing.project, "includedProject1", projectRoot.resolve("../includedProject1"))
      assertContentRoots(importing.project, "includedProject1.main", projectRoot.resolve("../includedProject1/src/main"))
      assertContentRoots(importing.project, "includedProject1.test", projectRoot.resolve("../includedProject1/src/test"))
      assertContentRoots(importing.project, "includedProject2", projectRoot.resolve("../includedProject2"))
      assertContentRoots(importing.project, "includedProject2.main", projectRoot.resolve("../includedProject2/src/main"))
      assertContentRoots(importing.project, "includedProject2.test", projectRoot.resolve("../includedProject2/src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once"
      }
    }
  }

  @Test
  fun `test workspace entities configuration in the Gradle project with buildSrc`() {

    // The buildSrc should be resolved on the second Gradle call for Gradle versions order than 8.0.
    // However, IDEA should keep the old buildSrc modules in the next re-syncs.
    val isBuildSrcResolvedOnSecondCall = importing.isGradleOlderThan("8.0")

    val projectRoot = importing.projectRoot.toNioPath()

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)
    val rootProjectId = GradleProjectEntityId(rootBuildId, ":")

    val buildSrcBuildUrl = rootBuildUrl.append("buildSrc")
    val buildSrcBuildId = GradleBuildEntityId(externalProjectId, buildSrcBuildUrl)
    val buildSrcProjectId = GradleProjectEntityId(
      buildId = buildSrcBuildId,
      identityPath = if (isBuildSrcResolvedOnSecondCall) ":" else ":buildSrc"
    )

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      val isBuildSrcShouldBeResolved = AtomicBoolean(!isBuildSrcResolvedOnSecondCall)

      whenSyncPhaseCompleted(GradleSyncPhase.PROJECT_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          when {
            !isBuildSrcShouldBeResolved.getAndSet(true) -> {
              assertModules(importing.project, "project")

              assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
              assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
              assertEntities<GradleProjectEntity>(importing.project, rootProjectId)

              assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
              assertGradleProjectEntity(
                importing.project, projectUrl = rootBuildUrl,
                buildId = rootBuildId, path = ":",
                linkedProjectId = "project", identityPath = ":",
                moduleName = "project"
              )

              assertContentRoots(importing.project, "project", projectRoot)
            }
            isBuildSrcResolvedOnSecondCall -> {
              assertModules(importing.project, "project", "project.main", "project.test", "project.buildSrc")

              assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
              assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
              assertEntities<GradleProjectEntity>(importing.project, rootProjectId, buildSrcProjectId)

              assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
              assertGradleProjectEntity(
                importing.project, projectUrl = rootBuildUrl,
                buildId = rootBuildId, path = ":",
                linkedProjectId = "project", identityPath = ":",
                moduleName = "project"
              )

              assertGradleBuildEntity(importing.project, buildSrcBuildUrl, externalProjectId, listOf(buildSrcProjectId))
              assertGradleProjectEntity(
                importing.project,
                projectUrl = buildSrcBuildUrl,
                buildId = buildSrcBuildId, path = ":",
                // for Gradle < 8.0, linkedProjectId and identityPath are calculated incorrectly because buildSrc is synced separately
                linkedProjectId = "project:buildSrc", identityPath = ":",
                moduleName = "project.buildSrc"
              )

              assertContentRoots(importing.project, "project", projectRoot)
              assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
              assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
              assertContentRoots(importing.project, "project.buildSrc", projectRoot.resolve("buildSrc"))
            }
            else -> {
              assertModules(importing.project, "project", "project.buildSrc")

              assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
              assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
              assertEntities<GradleProjectEntity>(importing.project, rootProjectId, buildSrcProjectId)

              assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
              assertGradleProjectEntity(
                importing.project, projectUrl = rootBuildUrl,
                buildId = rootBuildId, path = ":",
                linkedProjectId = "project", identityPath = ":",
                moduleName = "project"
              )

              assertGradleBuildEntity(importing.project, buildSrcBuildUrl, externalProjectId, listOf(buildSrcProjectId))
              assertGradleProjectEntity(
                importing.project, projectUrl = buildSrcBuildUrl,
                buildId = buildSrcBuildId, path = ":",
                linkedProjectId = ":buildSrc", identityPath = ":buildSrc",
                moduleName = "project.buildSrc"
              )

              assertContentRoots(importing.project, "project", projectRoot)
              assertContentRoots(importing.project, "project.buildSrc", projectRoot.resolve("buildSrc"))
            }
          }
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createSettingsFile("buildSrc") {}
      importing.createBuildFile("buildSrc") {
        withPlugin("groovy")
        addImplementationDependency(code("gradleApi()"))
        addImplementationDependency(code("localGroovy()"))
      }
      importing.createBuildFile {
        withJavaPlugin()
      }

      importing.importProject()

      assertModules(
        importing.project,
        "project", "project.main", "project.test",
        "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test"
      )

      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId, buildSrcProjectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )

      assertGradleBuildEntity(importing.project, buildSrcBuildUrl, externalProjectId, listOf(buildSrcProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = buildSrcBuildUrl,
        buildId = buildSrcBuildId, path = ":",
        // for Gradle < 8.0, linkedProjectId and identityPath are calculated incorrectly because buildSrc is synced separately
        linkedProjectId = when (isBuildSrcResolvedOnSecondCall) {
          true -> "project:buildSrc"
          else -> ":buildSrc" // correct value
        },
        identityPath = when (isBuildSrcResolvedOnSecondCall) {
          true -> ":"
          else -> ":buildSrc" // correct value
        },
        moduleName = "project.buildSrc"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertContentRoots(importing.project, "project.buildSrc", projectRoot.resolve("buildSrc"))
      assertContentRoots(importing.project, "project.buildSrc.main", projectRoot.resolve("buildSrc/src/main"))
      assertContentRoots(importing.project, "project.buildSrc.test", projectRoot.resolve("buildSrc/src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      if (isBuildSrcResolvedOnSecondCall) {
        contentRootContributorAssertion.assertListenerState(2) {
          "The project loaded phase should be finished twice.\n" +
          "The buildSrc should be resolved on the second Gradle call for Gradle versions order than 8.0."
        }
      }
      else {
        contentRootContributorAssertion.assertListenerState(1) {
          "The project loaded phase should be finished only once."
        }
      }
    }

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.PROJECT_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(
            importing.project,
            "project", "project.main", "project.test",
            "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test"
          )
          assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId, buildSrcProjectId)

          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
          assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
          assertContentRoots(importing.project, "project.buildSrc", projectRoot.resolve("buildSrc"))
          assertContentRoots(importing.project, "project.buildSrc.main", projectRoot.resolve("buildSrc/src/main"))
          assertContentRoots(importing.project, "project.buildSrc.test", projectRoot.resolve("buildSrc/src/test"))
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createBuildFile("buildSrc") {
        withPlugin("groovy")
        addImplementationDependency(code("gradleApi()"))
        addImplementationDependency(code("localGroovy()"))
      }
      importing.createBuildFile {
        withJavaPlugin()
      }

      importing.importProject()

      importing.assertModules(
        "project", "project.main", "project.test",
        "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test"
      )
      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId, buildSrcProjectId)

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
      assertContentRoots(importing.project, "project.buildSrc", projectRoot.resolve("buildSrc"))
      assertContentRoots(importing.project, "project.buildSrc.main", projectRoot.resolve("buildSrc/src/main"))
      assertContentRoots(importing.project, "project.buildSrc.test", projectRoot.resolve("buildSrc/src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      if (isBuildSrcResolvedOnSecondCall) {
        contentRootContributorAssertion.assertListenerState(2) {
          "The project loaded phase should be finished twice. " +
          "The Gradle older than 8.0 cannot resolve buildSrc by the one Gradle call."
        }
      }
      else {
        contentRootContributorAssertion.assertListenerState(1) {
          "The project loaded phase should be finished only once"
        }
      }
    }
  }

  @Test
  fun `test workspace entities configuration outside project root`() {

    val projectRoot = importing.projectRoot.toNioPath()
    val externalProjectRoot = importing.testDir.resolve("external/project/root")

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)
    val rootProjectId = GradleProjectEntityId(rootBuildId, ":")

    Assertions.assertFalse(projectRoot.startsWith(externalProjectRoot)) {
      """
        |External project root shouldn't be under the project root.
        |Project root: $projectRoot
        |External project root: $externalProjectRoot
      """.trimMargin()
    }

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.SOURCE_SET_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(importing.project, "project", "project.main", "project.test")

          assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId)

          assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = rootBuildUrl,
            buildId = rootBuildId, path = ":",
            linkedProjectId = "project", identityPath = ":",
            moduleName = "project"
          )

          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"), externalProjectRoot.resolve("src/main"))
          assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createBuildFile {
        withJavaPlugin()
        addPostfix("""
          |sourceSets.main.java.srcDirs += "${externalProjectRoot.resolve("src/main/java").invariantSeparatorsPathString}"
        """.trimMargin())
      }

      importing.importProject()

      assertModules(importing.project, "project", "project.main", "project.test")

      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src/main"), externalProjectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "project.test", projectRoot.resolve("src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once"
      }
    }
  }

  @Test
  fun `test workspace entities configuration with single source root`() {

    val projectRoot = importing.projectRoot.toNioPath()

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)
    val rootProjectId = GradleProjectEntityId(rootBuildId, ":")

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.SOURCE_SET_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(importing.project, "project", "project.main", "project.test")

          assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId)

          assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = rootBuildUrl,
            buildId = rootBuildId, path = ":",
            linkedProjectId = "project", identityPath = ":",
            moduleName = "project"
          )

          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "project.main", projectRoot.resolve("src"))
          assertContentRoots(importing.project, "project.test")
        }
      }

      importing.createSettingsFile {
        setProjectName("project")
      }
      importing.createBuildFile {
        withJavaPlugin()
        addPostfix("""
          |sourceSets.main.java.srcDirs = ["src"]
          |sourceSets.main.resources.srcDirs = []
          |sourceSets.test.java.srcDirs = []
          |sourceSets.test.resources.srcDirs = []
        """.trimMargin())
      }

      importing.importProject()

      assertModules(importing.project, "project", "project.main", "project.test")

      assertEntities<ExternalProjectEntity>(importing.project, externalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, externalProjectId, listOf(rootProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "project.main", projectRoot.resolve("src"))
      assertContentRoots(importing.project, "project.test")

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once"
      }
    }
  }

  @Test
  fun `test workspace entities creation for a linked project`() {

    val projectRoot = importing.projectRoot.toNioPath()
    importing.createSettingsFile {}
    importing.createBuildFile {}

    val rootExternalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val virtualFileManager = importing.project.workspaceModel.getVirtualFileUrlManager()
    val rootBuildUrl = projectRoot.toVirtualFileUrl(virtualFileManager)
    val rootBuildId = GradleBuildEntityId(rootExternalProjectId, rootBuildUrl)
    val rootProjectId = GradleProjectEntityId(rootBuildId, ":")

    importing.importProject()

    val linkedProjectRoot = projectRoot.getResolvedPath("../linked-project")
    val linkedExternalProjectId = ExternalProjectEntityId(linkedProjectRoot.toCanonicalPath())
    val linkedBuildUrl = linkedProjectRoot.toVirtualFileUrl(virtualFileManager)
    val linkedBuildId = GradleBuildEntityId(linkedExternalProjectId, linkedBuildUrl)
    val linkedProjectId = GradleProjectEntityId(linkedBuildId, ":")

    Disposer.newDisposable().use { disposable ->

      val contentRootContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.PROJECT_MODEL_PHASE, disposable) {
        contentRootContributorAssertion.trace {
          assertModules(importing.project, "project", "linked-project")

          assertEntities(importing.project, rootExternalProjectId, linkedExternalProjectId)
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId, linkedBuildId)
          assertEntities<GradleProjectEntity>(importing.project, rootProjectId, linkedProjectId)

          assertGradleBuildEntity(importing.project, rootBuildUrl, rootExternalProjectId, listOf(rootProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = rootBuildUrl,
            buildId = rootBuildId, path = ":",
            linkedProjectId = "project", identityPath = ":",
            moduleName = "project"
          )

          assertGradleBuildEntity(importing.project, linkedBuildUrl, linkedExternalProjectId, listOf(linkedProjectId))
          assertGradleProjectEntity(
            importing.project, projectUrl = linkedBuildUrl,
            buildId = linkedBuildId, path = ":",
            linkedProjectId = "linked-project", identityPath = ":",
            moduleName = "linked-project"
          )

          assertContentRoots(importing.project, "project", projectRoot)
          assertContentRoots(importing.project, "linked-project", linkedProjectRoot)
        }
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

      assertModules(importing.project, "project", "linked-project", "linked-project.main", "linked-project.test")

      assertEntities(importing.project, rootExternalProjectId, linkedExternalProjectId)
      assertEntities<GradleBuildEntity>(importing.project, rootBuildId, linkedBuildId)
      assertEntities<GradleProjectEntity>(importing.project, rootProjectId, linkedProjectId)

      assertGradleBuildEntity(importing.project, rootBuildUrl, rootExternalProjectId, listOf(rootProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = rootBuildUrl,
        buildId = rootBuildId, path = ":",
        linkedProjectId = "project", identityPath = ":",
        moduleName = "project"
      )

      assertGradleBuildEntity(importing.project, linkedBuildUrl, linkedExternalProjectId, listOf(linkedProjectId))
      assertGradleProjectEntity(
        importing.project, projectUrl = linkedBuildUrl,
        buildId = linkedBuildId, path = ":",
        linkedProjectId = "linked-project", identityPath = ":",
        moduleName = "linked-project"
      )

      assertContentRoots(importing.project, "project", projectRoot)
      assertContentRoots(importing.project, "linked-project", linkedProjectRoot)
      assertContentRoots(importing.project, "linked-project.main", linkedProjectRoot.resolve("src/main"))
      assertContentRoots(importing.project, "linked-project.test", linkedProjectRoot.resolve("src/test"))

      contentRootContributorAssertion.assertListenerFailures()
      contentRootContributorAssertion.assertListenerState(1) {
        "The project info resolution should be started only once."
      }
    }
  }
}