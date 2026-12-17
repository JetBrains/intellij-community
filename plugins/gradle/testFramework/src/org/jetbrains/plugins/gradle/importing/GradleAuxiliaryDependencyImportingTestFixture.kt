// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleAuxiliaryDependencyImportingFixtures")

package org.jetbrains.plugins.gradle.importing

import com.intellij.buildsystem.model.unified.UnifiedCoordinates
import com.intellij.gradle.testFramework.GradleImportingTestVersions
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.utils.io.deleteRecursively
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.service.cache.GradleLocalCacheHelper
import org.jetbrains.plugins.gradle.settings.GradleSystemSettings
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.params.provider.Arguments
import java.util.function.Consumer
import java.util.stream.Stream

/**
 * Adds the setup of an auxiliary dependency importing test for [scenario]:
 * it deletes the cached junit 4.12 artifacts and sets the "download sources" option of the IDE.
 *
 * The importing fixture needs [GradleAuxiliaryDependencyImportingTestFixture.importingOptions] of the same [scenario].
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleAuxiliaryDependencyImportingFixture(
  scenario: GradleAuxiliaryDependencyImportingTestFixture.TestScenario,
): TestFixture<GradleAuxiliaryDependencyImportingTestFixture> = testFixture("gradleAuxiliaryDependencyImportingFixture") {
  val importing = this@gradleAuxiliaryDependencyImportingFixture.init()
  importing.gradleUserHome.resolve(GradleAuxiliaryDependencyImportingTestFixture.DEPENDENCY_CACHE_PATH)
    .deleteRecursively()
  GradleSystemSettings.getInstance().isDownloadSources = scenario.ideaDownloadSourcesValue
  initialized(GradleAuxiliaryDependencyImportingTestFixture(importing, scenario)) {
    GradleSystemSettings.getInstance().isDownloadSources = false
  }
}

/**
 * The assertions of an auxiliary dependency importing test: the library order entries and the cached sources and Javadoc.
 */
class GradleAuxiliaryDependencyImportingTestFixture internal constructor(
  val importing: GradleImportingTestFixture,
  val settings: TestScenario,
) {

  fun assertSingleLibraryOrderEntry(moduleName: String, dependencyName: String): LibraryOrderEntry {
    val moduleLibDeps = importing.getModuleLibDeps(moduleName, dependencyName)
    assertThat(moduleLibDeps).hasSize(1)
    return moduleLibDeps.single()
  }

  fun assertDependencyInGradleCache(dependency: String) {
    val (groupId, artifactId, version) = dependency.split(":")
    val coordinates = UnifiedCoordinates(groupId, artifactId, version)
    val components = GradleLocalCacheHelper.findArtifactComponents(
      coordinates, importing.gradleUserHome, setOf(LibraryPathType.BINARY, LibraryPathType.SOURCE, LibraryPathType.DOC)
    )
    assertThat(components[LibraryPathType.BINARY]).isNotEmpty()
    if (settings.sourcesExpected) {
      assertThat(components[LibraryPathType.SOURCE]).isNotEmpty()
    }
    else {
      assertThat(components[LibraryPathType.SOURCE]).isNull()
    }
    if (settings.javadocExpected) {
      assertThat(components[LibraryPathType.DOC]).isNotEmpty()
    }
    else {
      assertThat(components[LibraryPathType.DOC]).isNull()
    }
  }

  /** One combination of the download settings and the expected sources and Javadoc. Its name is part of the names of the parameterized runs. */
  data class TestScenario(
    val pluginDownloadSourcesValue: Boolean?,
    val ideaDownloadSourcesValue: Boolean,
    val forceDownloadSourcesFlagValue: Boolean?,
    val forceDownloadJavadocsFlagValue: Boolean?,
    val sourcesExpected: Boolean,
    val pluginDownloadJavadocValue: Boolean?,
    val javadocExpected: Boolean,
  ) {
    fun isIdeaPluginRequired(): Boolean = pluginDownloadJavadocValue != null || pluginDownloadSourcesValue != null
  }

  companion object {
    private const val FORCE_DOWNLOAD_SOURCES_ARGUMENT_PROPERTY_NAME = "idea.gradle.download.sources.force"
    private const val FORCE_DOWNLOAD_JAVADOCS_ARGUMENT_PROPERTY_NAME = "idea.gradle.download.javadocs.force"
    internal const val DEPENDENCY_CACHE_PATH = "caches/modules-2/files-2.1/junit/junit/4.12/"

    /**
     * The importing hooks of an auxiliary dependency importing test for [scenario]:
     * the Windows assumption before the setup and the forced download flags as Gradle VM options.
     * [extraGradleVmOptions] adds the VM options of a subclass after them.
     */
    @JvmStatic
    @JvmOverloads
    fun importingOptions(
      scenario: TestScenario,
      extraGradleVmOptions: Consumer<MutableSet<String>> = Consumer { },
    ): Consumer<GradleImportingFixtureOptions> = Consumer { options ->
      options.beforeSetUp = Runnable {
        Assumptions.assumeFalse(
          SystemInfo.isWindows,
          "Can not run on Windows. The test locks native library files in test directory and can not be torn down properly.",
        )
      }
      options.gradleVmOptions = Consumer { vmOptions ->
        if (scenario.forceDownloadSourcesFlagValue != null) {
          vmOptions.add("-D$FORCE_DOWNLOAD_SOURCES_ARGUMENT_PROPERTY_NAME=${scenario.forceDownloadSourcesFlagValue}")
        }
        if (scenario.forceDownloadJavadocsFlagValue != null) {
          vmOptions.add("-D$FORCE_DOWNLOAD_JAVADOCS_ARGUMENT_PROPERTY_NAME=${scenario.forceDownloadJavadocsFlagValue}")
        }
        extraGradleVmOptions.accept(vmOptions)
      }
    }

    /**
     * The test arguments: the last 3 Gradle versions times [TEST_CASE_MATRIX].
     * Use it with `@ParameterizedClass(name = "gradleVersion={0}, settings={1}")` and
     * `@MethodSource("org.jetbrains.plugins.gradle.importing.GradleAuxiliaryDependencyImportingTestFixture#testParameters")`.
     */
    @JvmStatic
    fun testParameters(): Stream<Arguments> {
      val result = ArrayList<Arguments>()
      for (version in GradleImportingTestVersions.supportedGradleVersions().takeLast(3)) {
        for (testCase in TEST_CASE_MATRIX) {
          result.add(Arguments.of(version, testCase))
        }
      }
      return result.stream()
    }

    @JvmField
    val TEST_CASE_MATRIX: List<TestScenario> = listOf(
      // sources tests
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = true,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = true, pluginDownloadJavadocValue = false, javadocExpected = false,
      ),
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = false,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = false, pluginDownloadJavadocValue = false, javadocExpected = false,
      ),
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = false, forceDownloadSourcesFlagValue = null,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = true, pluginDownloadJavadocValue = false, javadocExpected = false,
      ),
      TestScenario(
        pluginDownloadSourcesValue = false, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = null,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = false, pluginDownloadJavadocValue = false, javadocExpected = false,
      ),
      TestScenario(
        pluginDownloadSourcesValue = false, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = true,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = true, pluginDownloadJavadocValue = false, javadocExpected = false,
      ),
      TestScenario(
        pluginDownloadSourcesValue = null, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = null,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = true, pluginDownloadJavadocValue = false, javadocExpected = false,
      ),
      TestScenario(
        pluginDownloadSourcesValue = null, ideaDownloadSourcesValue = false, forceDownloadSourcesFlagValue = null,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = false, pluginDownloadJavadocValue = false, javadocExpected = false,
      ),
      // javadoc tests
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = true,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = true, pluginDownloadJavadocValue = true, javadocExpected = true,
      ),
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = false,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = false, pluginDownloadJavadocValue = true, javadocExpected = true,
      ),
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = false, forceDownloadSourcesFlagValue = null,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = true, pluginDownloadJavadocValue = true, javadocExpected = true,
      ),
      TestScenario(
        pluginDownloadSourcesValue = false, ideaDownloadSourcesValue = false, forceDownloadSourcesFlagValue = false,
        forceDownloadJavadocsFlagValue = null, sourcesExpected = false, pluginDownloadJavadocValue = true, javadocExpected = true,
      ),
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = false,
        forceDownloadJavadocsFlagValue = false, sourcesExpected = false, pluginDownloadJavadocValue = true, javadocExpected = false,
      ),
      TestScenario(
        pluginDownloadSourcesValue = true, ideaDownloadSourcesValue = true, forceDownloadSourcesFlagValue = false,
        forceDownloadJavadocsFlagValue = true, sourcesExpected = false, pluginDownloadJavadocValue = false, javadocExpected = true,
      ),
    )
  }
}
