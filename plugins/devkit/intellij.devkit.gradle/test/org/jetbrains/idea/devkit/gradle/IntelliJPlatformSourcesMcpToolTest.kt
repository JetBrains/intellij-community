// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.gradle

import com.intellij.devkit.mcp.DevKitMcpToolset.IntelliJPlatformSourceArchiveKind
import com.intellij.devkit.mcp.DevKitMcpToolset.IntelliJPlatformSources
import com.intellij.devkit.mcp.resolveIntelliJPlatformSources
import com.intellij.gradle.testFramework.annotations.BaseGradleVersionSource
import com.intellij.gradle.testFramework.fixtures.gradleFixture
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.gradle.util.GradleVersion
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.BUILD_NUMBER
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_GROUP
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_METADATA
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_SOURCES_JAR
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_VERSION
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.LOCAL_IDE
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.PHPSTORM
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_GROUP
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_METADATA
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_SOURCES_JAR
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_VERSION
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SOURCES_JAR
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.VERSION
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.WEBSTORM
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createParentDirectories
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.time.Duration.Companion.minutes

/**
 * Tests the `resolve_intellij_platform_sources` MCP tool on a project that the Gradle sync imports.
 *
 * The tool reads the sources that the Gradle sync attaches to the IntelliJ Platform dependencies.
 * It runs on the IDE side, so the test runs against one Gradle version.
 */
@TestApplication
@ParameterizedClass
@BaseGradleVersionSource
class IntelliJPlatformSourcesMcpToolTest(gradleVersion: GradleVersion) {

  companion object {
    private const val API_ARCHIVE = "src_css-api.zip"
    private const val PLUGIN_VERSION = "1.2.3"
    private const val PLUGIN = "com.jetbrains.plugins:IdeaVIM:$PLUGIN_VERSION"
    private const val TEST_FRAMEWORK = "com.jetbrains.intellij.platform:test-framework:$BUILD_NUMBER"
    private const val BUILD_SOURCES_JAR = "ideaIC-$BUILD_NUMBER-sources.jar"

    private val TIMEOUT = 10.minutes
  }

  private val gradle = gradleFixture(gradleVersion)
  private val gradleProject by intelliJPlatformSourcesProjectFixture(gradle, gradleVersion)

  @Test
  fun `test sources attached by the sync are resolved`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("intellij.libraries.commons.cli" to listOf(COMMONS_CLI_METADATA), "app" to emptyList())
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = COMMONS_CLI_VERSION)
    gradleProject.importProjectWithDependencies(LOCAL_IDE)

    val sources = resolveSources()

    assertEquals(
      listOf(
        SOURCES_JAR to IntelliJPlatformSourceArchiveKind.PLATFORM,
        COMMONS_CLI_SOURCES_JAR to IntelliJPlatformSourceArchiveKind.LIBRARY,
      ),
      sources.archives.map { Path.of(it.path).name to it.kind },
    )
    for (archive in sources.archives) {
      assertTrue(Path.of(archive.path).isAbsolute, "The path must be absolute: ${archive.path}")
    }
    assertNull(sources.hint)
  }

  @Test
  fun `test sources of two dependencies are resolved one time`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createArtifact("com.jetbrains.intellij.phpstorm", "phpstorm", "")
    gradleProject.createArtifact("com.jetbrains.intellij.webstorm", "webstorm", "")
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.importProjectWithDependencies(PHPSTORM, WEBSTORM)

    val sources = resolveSources()

    val archive = sources.archives.single()
    assertEquals(SOURCES_JAR, Path.of(archive.path).name)
    assertEquals(IntelliJPlatformSourceArchiveKind.PLATFORM, archive.kind)
    assertNull(sources.hint)
  }

  @Test
  fun `test API archive of a bundled plugin is resolved`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("app" to emptyList())
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.importProjectWithDependencies(LOCAL_IDE)
    attachApiArchive()

    val sources = resolveSources()

    assertEquals(
      listOf(
        SOURCES_JAR to IntelliJPlatformSourceArchiveKind.PLATFORM,
        API_ARCHIVE to IntelliJPlatformSourceArchiveKind.API,
      ),
      sources.archives.map { Path.of(it.path).name to it.kind },
    )
    assertNull(sources.hint)
  }

  @Test
  fun `test library sources of a non-bundled plugin are resolved`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("app" to emptyList())
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    // No IntelliJ Platform has the version of the plugin, so the sync attaches only the library sources to the plugin.
    gradleProject.createArtifact("com.jetbrains.plugins", "IdeaVIM", "", SLF4J_METADATA, version = PLUGIN_VERSION)
    gradleProject.createArtifact(SLF4J_GROUP, "slf4j-api", "-sources", version = SLF4J_VERSION)
    gradleProject.importProjectWithDependencies(LOCAL_IDE, PLUGIN)

    val sources = resolveSources()

    assertEquals(
      listOf(
        SOURCES_JAR to IntelliJPlatformSourceArchiveKind.PLATFORM,
        SLF4J_SOURCES_JAR to IntelliJPlatformSourceArchiveKind.LIBRARY,
      ),
      sources.archives.map { Path.of(it.path).name to it.kind },
    )
    assertNull(sources.hint)
  }

  @Test
  fun `test sources of the test framework are resolved`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createArtifact("com.jetbrains.intellij.platform", "test-framework", "", version = BUILD_NUMBER)
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources", version = BUILD_NUMBER)
    gradleProject.importProjectWithDependencies(TEST_FRAMEWORK)

    val sources = resolveSources()

    assertEquals(
      listOf(BUILD_SOURCES_JAR to IntelliJPlatformSourceArchiveKind.PLATFORM),
      sources.archives.map { Path.of(it.path).name to it.kind },
    )
    assertNull(sources.hint)
  }

  @Test
  fun `test missing sources give a hint`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("app" to emptyList())
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.importProjectWithDependencies(LOCAL_IDE, downloadSources = false)

    val sources = resolveSources()

    assertThat(sources.archives).isEmpty()
    assertNotNull(sources.hint, "The result must have a hint")
  }

  @Test
  fun `test library sources without the IntelliJ Platform sources give a hint`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("intellij.libraries.commons.cli" to listOf(COMMONS_CLI_METADATA), "app" to emptyList())
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = COMMONS_CLI_VERSION)
    gradleProject.importProjectWithDependencies(LOCAL_IDE)

    val sources = resolveSources()

    assertEquals(
      listOf(COMMONS_CLI_SOURCES_JAR to IntelliJPlatformSourceArchiveKind.LIBRARY),
      sources.archives.map { Path.of(it.path).name to it.kind },
    )
    assertNotNull(sources.hint, "The result must have a hint")
  }

  @Test
  fun `test project without the IntelliJ Platform gives a hint`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.importProjectWithDependencies()

    val sources = resolveSources()

    assertThat(sources.archives).isEmpty()
    assertNotNull(sources.hint, "The result must have a hint")
  }

  private suspend fun resolveSources(): IntelliJPlatformSources =
    resolveIntelliJPlatformSources(gradleProject.project)

  /**
   * Creates the [API_ARCHIVE] archive in the `lib/src` directory of the local IDE and adds it to the sources of the `localIde` library,
   * in the way [IntelliJPlatformAttachSourcesProvider] does for a class of a bundled plugin.
   */
  private fun attachApiArchive() {
    val archive = Path.of(gradleProject.projectPath, "ivy/localIde/IC/$VERSION/lib/src/$API_ARCHIVE")
    ZipOutputStream(archive.createParentDirectories().outputStream()).use {
      it.putNextEntry(ZipEntry("com/intellij/css/Api.java"))
      it.write("package com.intellij.css; public class Api {}".toByteArray())
      it.closeEntry()
    }
    val archiveRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(archive)
      ?.let { JarFileSystem.getInstance().getJarRootForLocalFile(it) }
    assertNotNull(archiveRoot, "The archive '$archive' must have a root")

    val library = gradleProject.getLibrary(LOCAL_IDE)
    runWriteActionAndWait {
      val model = library.modifiableModel
      model.addRoot(archiveRoot!!, OrderRootType.SOURCES)
      model.commit()
    }
  }
}
