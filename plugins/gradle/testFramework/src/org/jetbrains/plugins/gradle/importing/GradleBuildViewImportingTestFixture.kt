// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleBuildViewImportingFixtures")

package org.jetbrains.plugins.gradle.importing

import com.intellij.build.BuildView
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.externalSystem.importing.ImportSpec
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.util.ExternalSystemBundle
import com.intellij.platform.testFramework.assertion.BuildViewNodeAssertion
import com.intellij.testFramework.fixtures.BuildViewTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.frameworkSupport.script.GradleScriptTreeBuilder
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.Assertions.assertEquals
import java.util.function.UnaryOperator

/**
 * The kind of [gradleBuildViewFixture]. Each kind replaces one JUnit 4 base.
 */
enum class GradleBuildViewKind {
  /**
   * `BuildViewMessagesImportingTestCase`: a delegated build with the project task manager, and an import failure fails no test.
   */
  BUILD_VIEW_MESSAGES,

  /**
   * `GradleOutputParsersMessagesImportingTestCase`: [BUILD_VIEW_MESSAGES], no Maven repository patch,
   * and the import arguments of [GradleBuildViewImportingTestFixture.enableStackTraceImportingOption]
   * and [GradleBuildViewImportingTestFixture.quietLogLevelImportingOption].
   */
  OUTPUT_PARSERS,

  /**
   * `GradleActionWithImportTestCase`: only the build view. The import settings stay as they are.
   */
  BUILD_VIEW_ONLY,
}

/**
 * Adds a [BuildViewTestFixture] to the importing fixture, with the setup of the JUnit 4 base that [kind] names.
 */
@TestOnly
@JvmOverloads
fun TestFixture<GradleImportingTestFixture>.gradleBuildViewFixture(
  kind: GradleBuildViewKind = GradleBuildViewKind.BUILD_VIEW_MESSAGES,
): TestFixture<GradleBuildViewImportingTestFixture> = testFixture("gradleBuildViewFixture($kind)") {
  val importing = this@gradleBuildViewFixture.init()
  if (kind != GradleBuildViewKind.BUILD_VIEW_ONLY) {
    importing.currentExternalProjectSettings.delegatedBuild = true
    importing.useProjectTaskManager = true
    // do not fail tests with failed builds
    importing.importFailureHandler = GradleImportingTestFixture.IGNORE_IMPORT_FAILURE_HANDLER
  }
  val buildViewTestFixture = BuildViewTestFixture(importing.project)
  val fixture = GradleBuildViewImportingTestFixture(importing, buildViewTestFixture)
  if (kind == GradleBuildViewKind.OUTPUT_PARSERS) {
    // do not inject repository
    importing.options.injectRepo = GradleImportingFixtureOptions.NO_REPOSITORY_PATCH
    val baseImportSpec = importing.options.importSpec
    importing.options.importSpec = UnaryOperator { fixture.customizeImportSpec(baseImportSpec.apply(it)) }
  }
  buildViewTestFixture.setUp()
  initialized(fixture) {
    buildViewTestFixture.tearDown()
  }
}

/**
 * Replaces the members of `BuildViewMessagesImportingTestCase`, `GradleOutputParsersMessagesImportingTestCase`
 * and `GradleActionWithImportTestCase`.
 */
class GradleBuildViewImportingTestFixture internal constructor(
  val importing: GradleImportingTestFixture,
  val buildViewTestFixture: BuildViewTestFixture,
) {

  val syncView: BuildView get() = buildViewTestFixture.syncView

  val buildView: BuildView get() = buildViewTestFixture.buildView

  /** The `--stacktrace` import option of `GradleOutputParsersMessagesImportingTestCase`. It works with [GradleBuildViewKind.OUTPUT_PARSERS]. */
  var enableStackTraceImportingOption: Boolean = false

  /** The `--quiet` import option of `GradleOutputParsersMessagesImportingTestCase`. It works with [GradleBuildViewKind.OUTPUT_PARSERS]. */
  var quietLogLevelImportingOption: Boolean = false

  fun BuildViewNodeAssertion.assertNodeWithDeprecatedGradleWarning() {
    assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
  }

  fun assertSyncViewRerunActions() {
    val rerunActions = buildViewTestFixture.getSyncViewRerunActions()
    assertEquals(1, rerunActions.size) { rerunActions.toString() }
    val reimportActionText = ExternalSystemBundle.message("action.refresh.project.text", GradleConstants.SYSTEM_ID.readableName)
    assertEquals(reimportActionText, rerunActions[0].templateText)
  }

  /** The `createImportSpec` of `GradleOutputParsersMessagesImportingTestCase`. */
  internal fun customizeImportSpec(baseImportSpec: ImportSpec): ImportSpec {
    val baseArguments = baseImportSpec.arguments
    val importSpecBuilder = ImportSpecBuilder(baseImportSpec)
    if (enableStackTraceImportingOption) {
      if (baseArguments == null || !baseArguments.contains("--stacktrace")) {
        importSpecBuilder.withArguments("${baseArguments} --stacktrace")
      }
    }
    else {
      if (baseArguments != null) {
        importSpecBuilder.withArguments(baseArguments.replace("--stacktrace", ""))
      }
    }
    if (quietLogLevelImportingOption) {
      if (baseArguments == null || !baseArguments.contains("--quiet")) {
        importSpecBuilder.withArguments("${baseArguments} --quiet")
      }
    }
    return importSpecBuilder.build()
  }

  companion object {
    /** The Maven repository of `GradleOutputParsersMessagesImportingTestCase`. */
    @JvmStatic
    val MAVEN_REPOSITORY: String = if (GradleImportingTestFixture.IS_UNDER_TEAMCITY) {
      "https://repo.labs.intellij.net/repo1"
    }
    else {
      "https://repo1.maven.org/maven2"
    }

    @JvmStatic
    fun GradleScriptTreeBuilder.mavenRepositoryWithArtifactMetadata(url: String) {
      call("maven") {
        assign("url", url)
        call("metadataSources") {
          call("mavenPom")
          call("artifact")
        }
      }
    }
  }
}

/**
 * Asserts the "Deprecated Gradle Version" node when the IDE deprecates [gradleVersion].
 * The companion function of the JUnit 4 `BuildViewMessagesImportingTestCase` delegates to this function.
 */
fun BuildViewNodeAssertion.assertNodeWithDeprecatedGradleWarning(gradleVersion: GradleVersion) {
  if (GradleJvmSupportMatrix.isGradleDeprecatedByIdea(gradleVersion)) {
    assertNode("Deprecated Gradle Version")
  }
}
