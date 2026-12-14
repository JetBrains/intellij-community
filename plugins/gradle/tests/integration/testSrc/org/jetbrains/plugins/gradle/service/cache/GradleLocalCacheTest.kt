// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.cache

import com.intellij.buildsystem.model.unified.UnifiedCoordinates
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.settings.GradleSystemSettings
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import kotlin.io.path.deleteIfExists

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleLocalCacheTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  private companion object {
    private const val DEPENDENCY = "junit:junit:4.12"
    private const val DEPENDENCY_JAR = "junit-4.12.jar"
    private const val DEPENDENCY_SOURCES_JAR = "junit-4.12-sources.jar"
    private const val DEPENDENCY_CACHE_ROOT = "caches/modules-2/files-2.1/junit/junit/4.12"
    private const val DEPENDENCY_SOURCES_JAR_CACHE_PATH = "$DEPENDENCY_CACHE_ROOT/a6c32b40bf3d76eca54e3c601e5d1470c86fcdfa/" +
                                                          DEPENDENCY_SOURCES_JAR
    private const val DEPENDENCY_JAR_CACHE_PATH = "$DEPENDENCY_CACHE_ROOT/2973d150c0dc1fefe998f834810d68f278ea58ec/$DEPENDENCY_JAR"
  }

  @BeforeEach
  fun setUp() {
    removeGradleCacheEntry(DEPENDENCY_SOURCES_JAR_CACHE_PATH)
    removeGradleCacheEntry(DEPENDENCY_JAR_CACHE_PATH)
    GradleSystemSettings.getInstance().isDownloadSources = true
  }

  @AfterEach
  fun tearDown() {
    GradleSystemSettings.getInstance().isDownloadSources = false
  }

  @Test
  fun `test find artifact in gradle cache by dependency notation`() {
    importing.importProject {
      withJavaPlugin()
      withIdeaPlugin()
      withMavenCentral()
      addTestImplementationDependency(DEPENDENCY)
    }
    val components = DEPENDENCY.split(":").let {
      val coordinates = UnifiedCoordinates(it[0], it[1], it[2])
      GradleLocalCacheHelper.findArtifactComponents(coordinates, importing.gradleUserHome, setOf(LibraryPathType.BINARY, LibraryPathType.SOURCE))
      }
    assertThat(components.size).isEqualTo(2)
    assertThat(components[LibraryPathType.BINARY]).hasSize(1).first().isEqualTo(importing.gradleUserHome.resolve(DEPENDENCY_JAR_CACHE_PATH))
    assertThat(components[LibraryPathType.SOURCE]).hasSize(1).first().isEqualTo(importing.gradleUserHome.resolve(DEPENDENCY_SOURCES_JAR_CACHE_PATH))
  }

  @Test
  fun `test find artifact in gradle cache by adjacent artifact path`() {
    importing.importProject {
      withJavaPlugin()
      withIdeaPlugin()
      withMavenCentral()
      addTestImplementationDependency(DEPENDENCY)
    }
    val dependencyRootPath = importing.gradleUserHome.resolve(DEPENDENCY_CACHE_ROOT)
    val components = GradleLocalCacheHelper.findAdjacentComponents(dependencyRootPath,
                                                                   setOf(LibraryPathType.BINARY, LibraryPathType.SOURCE))
    assertThat(components[LibraryPathType.BINARY]).hasSize(1).first().isEqualTo(importing.gradleUserHome.resolve(DEPENDENCY_JAR_CACHE_PATH))
    assertThat(components[LibraryPathType.SOURCE]).hasSize(1).first().isEqualTo(importing.gradleUserHome.resolve(DEPENDENCY_SOURCES_JAR_CACHE_PATH))
  }

  private fun removeGradleCacheEntry(cachePath: String) = importing.gradleUserHome.resolve(cachePath).run { deleteIfExists() }
}