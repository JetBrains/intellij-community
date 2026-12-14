// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing.syncAction

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.use
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.externalSystem.impl.workspaceModel.ExternalProjectEntityId
import com.intellij.platform.testFramework.assertion.WorkspaceAssertions.assertEntities
import com.intellij.platform.testFramework.assertion.listenerAssertion.ListenerAssertion
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntityId
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncPhase
import org.jetbrains.plugins.gradle.testFramework.assertions.assertVersionCatalogEntities
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.concurrent.atomic.AtomicBoolean

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleVersionCatalogSyncContributorTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  @TargetVersions("7.6+")
  fun `test version catalog entities for a simple project`() {
    val projectRoot = importing.projectRoot.toNioPath()

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)

    importing.createSettingsFile {
      setProjectName("project")
      addCode("""
        dependencyResolutionManagement {
          versionCatalogs {
            customLibs {
              from(files("custom.versions.toml"))
            }
            settingsLibs {
              library("groovy-core", "org.codehaus.groovy", "groovy").version("3.0.5")
            }
          }
        }
      """.trimIndent())
    }
    importing.createBuildFile {}
    importing.createProjectSubFile("gradle/libs.versions.toml", /* language=TOML */ """
      [libraries]
      some_test-library = { module = "org.junit.jupiter:junit-jupiter" }
      """.trimIndent()
    )
    importing.createProjectSubFile("custom.versions.toml", /* language=TOML */ """
      [libraries]
      some_test-library2 = { module = "org.junit.jupiter:junit-jupiter" }
      """.trimIndent()
    )

    Disposer.newDisposable().use { disposable ->
      val syncContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.ADDITIONAL_MODEL_PHASE, disposable) {
        syncContributorAssertion.trace {
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
          assertVersionCatalogEntities(
            importing.project, rootBuildUrl,
            Pair("libs", projectRoot.resolve("gradle/libs.versions.toml")),
            Pair("customLibs", projectRoot.resolve("custom.versions.toml")),
            // TODO add assertion for settingsLibs, once GradleVersionCatalogEntity creation for catalogs from settings is implemented
            //Pair("settingsLibs", projectRoot.resolve("settings.gradle")),
          )
        }
      }
      importing.importProject()

      assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
      assertVersionCatalogEntities(
        importing.project, rootBuildUrl,
        Pair("libs", projectRoot.resolve("gradle/libs.versions.toml")),
        Pair("customLibs", projectRoot.resolve("custom.versions.toml")),
        // TODO add assertion for settingsLibs, once GradleVersionCatalogEntity creation for catalogs from settings is implemented
        //Pair("settingsLibs", projectRoot.resolve("settings.gradle")),
      )

      syncContributorAssertion.assertListenerFailures()
      syncContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once"
      }
    }
  }

  @Test
  @TargetVersions("7.6+")
  fun `test version catalog entities for an included build`() {
    val projectRoot = importing.projectRoot.toNioPath()

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)
    importing.createSettingsFile {
      setProjectName("project")
      includeBuild("../includedBuild1")
    }
    importing.createBuildFile {}
    importing.createProjectSubFile("gradle/libs.versions.toml", /* language=TOML */ """
      [libraries]
      some_test-library = { module = "org.junit.jupiter:junit-jupiter" }
      """.trimIndent()
    )

    val includedBuildUrl = rootBuildUrl.parent!!.append("includedBuild1")
    val includedBuildId = GradleBuildEntityId(externalProjectId, includedBuildUrl)
    importing.createSettingsFile("../includedBuild1") {
      addCode("""
        dependencyResolutionManagement {
          versionCatalogs {
            customLibs {
              from(files("custom.versions.toml"))
            }
            settingsLibs {
              library("groovy-core", "org.codehaus.groovy", "groovy").version("3.0.5")
            }
          }
        }
      """.trimIndent())
    }
    importing.createBuildFile("../includedBuild1") {}
    importing.createProjectSubFile("../includedBuild1/gradle/libs.versions.toml", /* language=TOML */ """
      [libraries]
      some_test-library2 = { module = "org.junit.jupiter:junit-jupiter" }
      """.trimIndent()
    )
    importing.createProjectSubFile("../includedBuild1/custom.versions.toml", /* language=TOML */ """
      [libraries]
      some_test-library3 = { module = "org.junit.jupiter:junit-jupiter" }
      """.trimIndent()
    )

    Disposer.newDisposable().use { disposable ->
      val syncContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.ADDITIONAL_MODEL_PHASE, disposable) {
        syncContributorAssertion.trace {
          assertEntities<GradleBuildEntity>(importing.project, rootBuildId, includedBuildId)
          assertVersionCatalogEntities(
            importing.project, rootBuildUrl,
            Pair("libs", projectRoot.resolve("gradle/libs.versions.toml")),
          )
          assertVersionCatalogEntities(
            importing.project, includedBuildUrl,
            Pair("libs", projectRoot.resolve("../includedBuild1/gradle/libs.versions.toml")),
            Pair("customLibs", projectRoot.resolve("../includedBuild1/custom.versions.toml")),
            // TODO add assertion for settingsLibs, once GradleVersionCatalogEntity creation for catalogs from settings is implemented
            //Pair("settingsLibs", projectRoot.resolve("../includedBuild1/settings.gradle")),
          )
        }
      }
      importing.importProject()

      assertEntities<GradleBuildEntity>(importing.project, rootBuildId, includedBuildId)
      assertVersionCatalogEntities(
        importing.project, rootBuildUrl,
        Pair("libs", projectRoot.resolve("gradle/libs.versions.toml")),
      )
      assertVersionCatalogEntities(
        importing.project, includedBuildUrl,
        Pair("libs", projectRoot.resolve("../includedBuild1/gradle/libs.versions.toml")),
        Pair("customLibs", projectRoot.resolve("../includedBuild1/custom.versions.toml")),
        // TODO add assertion for settingsLibs, once GradleVersionCatalogEntity creation for catalogs from settings is implemented
        //Pair("settingsLibs", projectRoot.resolve("../includedBuild1/settings.gradle")),
      )

      syncContributorAssertion.assertListenerFailures()
      syncContributorAssertion.assertListenerState(1) {
        "The project loaded phase should be finished only once"
      }
    }
  }

  //https://docs.gradle.org/current/userguide/version_catalogs.html#sec:buildsrc-version-catalog
  @Test
  @TargetVersions("7.6+")
  fun `test version catalog entities for buildSrc`() {
    // The buildSrc should be resolved on the second Gradle call for Gradle versions order than 8.0.
    // However, IDEA should keep the old buildSrc modules in the next re-syncs.
    val isBuildSrcResolvedOnSecondCall = importing.isGradleOlderThan("8.0")

    val projectRoot = importing.projectRoot.toNioPath()

    val externalProjectId = ExternalProjectEntityId(projectRoot.toCanonicalPath())
    val rootBuildUrl = projectRoot.toVirtualFileUrl(importing.project.workspaceModel.getVirtualFileUrlManager())
    val rootBuildId = GradleBuildEntityId(externalProjectId, rootBuildUrl)
    importing.createSettingsFile {
      setProjectName("project")
    }
    importing.createBuildFile {}

    val buildSrcBuildUrl = rootBuildUrl.append("buildSrc")
    val buildSrcBuildId = GradleBuildEntityId(externalProjectId, buildSrcBuildUrl)
    importing.createSettingsFile("buildSrc") {
      addCode("""
        dependencyResolutionManagement {
          versionCatalogs {
            customLibs {
              from(files("custom.versions.toml"))
            }
            settingsLibs {
              library("groovy-core", "org.codehaus.groovy", "groovy").version("3.0.5")
            }
          }
        }
      """.trimIndent())
    }
    importing.createBuildFile("buildSrc") {}
    importing.createProjectSubFile("buildSrc/custom.versions.toml", /* language=TOML */ """
      [libraries]
      some_test-library = { module = "org.junit.jupiter:junit-jupiter" }
      """.trimIndent()
    )

    val isBuildSrcShouldBeResolved = AtomicBoolean(!isBuildSrcResolvedOnSecondCall)
    Disposer.newDisposable().use { disposable ->
      val syncContributorAssertion = ListenerAssertion()

      whenSyncPhaseCompleted(GradleSyncPhase.ADDITIONAL_MODEL_PHASE, disposable) {
        syncContributorAssertion.trace {
          when {
            !isBuildSrcShouldBeResolved.getAndSet(true) -> {
              assertEntities<GradleBuildEntity>(importing.project, rootBuildId)
              assertVersionCatalogEntities(importing.project, buildSrcBuildUrl) {
                "No GradleVersionCatalogEntity expected."
              }
            }
            isBuildSrcResolvedOnSecondCall -> {
              assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
              assertVersionCatalogEntities(
                importing.project, buildSrcBuildUrl,
                Pair("customLibs", projectRoot.resolve("buildSrc/custom.versions.toml")),
                // TODO add assertion for settingsLibs, once GradleVersionCatalogEntity creation for catalogs from settings is implemented
                //Pair("settingsLibs", projectRoot.resolve("buildSrc/settings.gradle")),
              )
            }
            else -> {
              assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
              assertVersionCatalogEntities(
                importing.project, buildSrcBuildUrl,
                Pair("customLibs", projectRoot.resolve("buildSrc/custom.versions.toml")),
                // TODO add assertion for settingsLibs, once GradleVersionCatalogEntity creation for catalogs from settings is implemented
                //Pair("settingsLibs", projectRoot.resolve("buildSrc/settings.gradle")),
              )
            }
          }
        }
      }
      importing.importProject()

      assertEntities<GradleBuildEntity>(importing.project, rootBuildId, buildSrcBuildId)
      assertVersionCatalogEntities(
        importing.project, buildSrcBuildUrl,
        Pair("customLibs", projectRoot.resolve("buildSrc/custom.versions.toml")),
      )

      syncContributorAssertion.assertListenerFailures()
      if (isBuildSrcResolvedOnSecondCall) {
        syncContributorAssertion.assertListenerState(2) {
          "The project loaded phase should be finished twice. " +
          "The Gradle older than 8.0 cannot resolve buildSrc by the one Gradle call."
        }
      }
      else {
        syncContributorAssertion.assertListenerState(1) {
          "The project loaded phase should be finished only once"
        }
      }
    }
  }

  // TODO implement
  // https://docs.gradle.org/current/userguide/version_catalogs.html#sec:importing-published-catalog
  @Disabled("Not yet implemented")
  fun `test version catalog entities for published catalog`() {}
}