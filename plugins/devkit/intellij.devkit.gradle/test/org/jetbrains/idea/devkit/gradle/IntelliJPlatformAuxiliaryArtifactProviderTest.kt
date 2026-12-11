// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.gradle

import com.intellij.gradle.testFramework.annotations.AllGradleVersionsSource
import com.intellij.gradle.testFramework.fixtures.gradleFixture
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.gradle.util.GradleVersion
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_GROUP
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_METADATA
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_SOURCES_JAR
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.COMMONS_CLI_VERSION
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.LOCAL_IDE
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.OLD_COMMONS_CLI_METADATA
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.OLD_COMMONS_CLI_SOURCES_JAR
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.OLD_COMMONS_CLI_VERSION
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.PHPSTORM
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_GROUP
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_METADATA
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_SOURCES_JAR
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SLF4J_VERSION
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.SOURCES_JAR
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.VERSION
import org.jetbrains.idea.devkit.gradle.IntelliJPlatformSourcesProjectFixture.Companion.WEBSTORM
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import kotlin.time.Duration.Companion.minutes

/**
 * Tests that the Gradle sync attaches the IntelliJ Platform sources with [com.intellij.devkit.gradle.tooling.IntelliJPlatformAuxiliaryArtifactProvider].
 *
 * The PhpStorm and WebStorm dependencies get the sources of IntelliJ IDEA Community (`com.jetbrains.intellij.idea:ideaIC`).
 * A jar with the Maven metadata of a bundled third-party library gets the sources of that library.
 */
@TestApplication
@ParameterizedClass
@AllGradleVersionsSource
class IntelliJPlatformAuxiliaryArtifactProviderTest(gradleVersion: GradleVersion) {

  private companion object {
    val TIMEOUT = 10.minutes
  }

  private val gradle = gradleFixture(gradleVersion)
  private val gradleProject by intelliJPlatformSourcesProjectFixture(gradle, gradleVersion)

  @Test
  fun `test sources are attached during sync`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createArtifact("com.jetbrains.intellij.phpstorm", "phpstorm", "")
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")

    gradleProject.importProjectWithDependencies(PHPSTORM)

    val sourceUrls = getPhpStormSourceUrls()
    assertTrue(sourceUrls.any { it.endsWith("$SOURCES_JAR!/") }, "The sources of '$PHPSTORM' must contain '$SOURCES_JAR': $sourceUrls")
  }

  @Test
  fun `test missing sources are reported`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createArtifact("com.jetbrains.intellij.phpstorm", "phpstorm", "")
    gradleProject.createArtifact("com.jetbrains.intellij.webstorm", "webstorm", "")

    gradleProject.importProjectWithDependencies(PHPSTORM, WEBSTORM)

    assertTrue(getPhpStormSourceUrls().none { it.contains(SOURCES_JAR) })
  }

  @Test
  fun `test library sources are attached to the jar with Maven metadata`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("intellij.libraries.commons.cli" to listOf(COMMONS_CLI_METADATA), "app" to emptyList())
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = COMMONS_CLI_VERSION)

    gradleProject.importProjectWithDependencies(LOCAL_IDE)

    // The IDE can merge the jars of one component into one library, so the jar can also carry the IntelliJ Platform sources.
    val sourceUrls = getLocalIdeSourceUrls()
    val librarySourceUrls = sourceUrls.getValue("intellij.libraries.commons.cli.jar")
    assertTrue(librarySourceUrls.any { it.endsWith("$COMMONS_CLI_SOURCES_JAR!/") },
               "The jar with Maven metadata must get '$COMMONS_CLI_SOURCES_JAR': $librarySourceUrls")

    val platformSourceUrls = sourceUrls.getValue("app.jar")
    assertTrue(platformSourceUrls.any { it.endsWith("$SOURCES_JAR!/") },
               "The other jar of the component must keep '$SOURCES_JAR': $platformSourceUrls")
  }

  @Test
  fun `test single jar component keeps the platform sources`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createArtifact("com.jetbrains.intellij.phpstorm", "phpstorm", "", COMMONS_CLI_METADATA)
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = COMMONS_CLI_VERSION)

    gradleProject.importProjectWithDependencies(PHPSTORM)

    val sourceUrls = getPhpStormSourceUrls()
    assertTrue(sourceUrls.any { it.endsWith("$SOURCES_JAR!/") }, "The single jar must keep '$SOURCES_JAR': $sourceUrls")
    assertTrue(sourceUrls.none { it.contains(COMMONS_CLI_SOURCES_JAR) })
  }

  @Test
  fun `test library module gets the library sources`(): Unit = timeoutRunBlocking(TIMEOUT) {
    val module = "bundledModule:intellij.libraries.commons.cli:IC-$VERSION"
    gradleProject.createArtifact("bundledModule", "intellij.libraries.commons.cli", "", COMMONS_CLI_METADATA, version = "IC-$VERSION")
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = COMMONS_CLI_VERSION)

    gradleProject.importProjectWithDependencies(module)

    val sourceUrls = gradleProject.getSourceUrls(module)
    assertTrue(sourceUrls.any { it.endsWith("$COMMONS_CLI_SOURCES_JAR!/") },
               "The library module must get '$COMMONS_CLI_SOURCES_JAR': $sourceUrls")
  }

  @Test
  fun `test merged platform jar keeps the platform sources when every jar has Maven metadata`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("intellij.libraries.commons.cli" to listOf(COMMONS_CLI_METADATA), "intellij.platform.ide.impl" to listOf(SLF4J_METADATA))
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = COMMONS_CLI_VERSION)
    gradleProject.createArtifact(SLF4J_GROUP, "slf4j-api", "-sources", version = SLF4J_VERSION)

    gradleProject.importProjectWithDependencies(LOCAL_IDE)

    val sourceUrls = getLocalIdeSourceUrls()
    val librarySourceUrls = sourceUrls.getValue("intellij.libraries.commons.cli.jar")
    assertTrue(librarySourceUrls.any { it.endsWith("$COMMONS_CLI_SOURCES_JAR!/") },
               "The library jar must get '$COMMONS_CLI_SOURCES_JAR': $librarySourceUrls")

    val platformSourceUrls = sourceUrls.getValue("intellij.platform.ide.impl.jar")
    assertTrue(platformSourceUrls.any { it.endsWith("$SOURCES_JAR!/") },
               "The merged platform jar must keep '$SOURCES_JAR': $platformSourceUrls")
    assertTrue(platformSourceUrls.none { it.contains(SLF4J_SOURCES_JAR) },
               "The merged platform jar must not get '$SLF4J_SOURCES_JAR': $platformSourceUrls")
  }

  @Test
  fun `test two versions of one library get their own sources`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("app" to emptyList(),
                   "intellij.libraries.commons.cli" to listOf(COMMONS_CLI_METADATA),
                   "intellij.maven" to listOf(OLD_COMMONS_CLI_METADATA))
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = COMMONS_CLI_VERSION)
    gradleProject.createArtifact(COMMONS_CLI_GROUP, "commons-cli", "-sources", version = OLD_COMMONS_CLI_VERSION)

    gradleProject.importProjectWithDependencies(LOCAL_IDE)

    val sourceUrls = getLocalIdeSourceUrls()
    val librarySourceUrls = sourceUrls.getValue("intellij.libraries.commons.cli.jar")
    assertTrue(librarySourceUrls.any { it.endsWith("$COMMONS_CLI_SOURCES_JAR!/") },
               "The library jar must get '$COMMONS_CLI_SOURCES_JAR': $librarySourceUrls")

    val mergedSourceUrls = sourceUrls.getValue("intellij.maven.jar")
    assertTrue(mergedSourceUrls.any { it.endsWith("$OLD_COMMONS_CLI_SOURCES_JAR!/") },
               "The jar with the older library must get '$OLD_COMMONS_CLI_SOURCES_JAR': $mergedSourceUrls")
  }

  @Test
  fun `test missing library sources are skipped`(): Unit = timeoutRunBlocking(TIMEOUT) {
    gradleProject.createLocalIde("intellij.libraries.commons.cli" to listOf(COMMONS_CLI_METADATA), "app" to emptyList())
    gradleProject.createArtifact("com.jetbrains.intellij.idea", "ideaIC", "-sources")

    gradleProject.importProjectWithDependencies(LOCAL_IDE)

    val sourceUrls = getLocalIdeSourceUrls().getValue("intellij.libraries.commons.cli.jar")
    assertTrue(sourceUrls.any { it.endsWith("$SOURCES_JAR!/") }, "The jar must fall back to '$SOURCES_JAR': $sourceUrls")
  }

  private fun getPhpStormSourceUrls(): List<String> = gradleProject.getSourceUrls(PHPSTORM)

  /**
   * Returns the sources URLs of the `localIde` library of every module, by the file name of each classes jar.
   * The Gradle import merges the jars of one component into one library, so every jar maps to the sources roots of the whole library.
   */
  private fun getLocalIdeSourceUrls(): Map<String, List<String>> {
    val result = ModuleManager.getInstance(gradleProject.project).modules
      .flatMap { module -> ModuleRootManager.getInstance(module).orderEntries.filterIsInstance<LibraryOrderEntry>() }
      .flatMap { entry ->
        entry.getRootUrls(OrderRootType.CLASSES)
          .filter { url -> url.contains("/localIde/") }
          .map { url -> url.removeSuffix("!/").substringAfterLast('/') to entry.getRootUrls(OrderRootType.SOURCES).toList() }
      }
      .toMap()
    assertTrue(result.isNotEmpty(), "The libraries of '$LOCAL_IDE' must exist")
    return result
  }
}
