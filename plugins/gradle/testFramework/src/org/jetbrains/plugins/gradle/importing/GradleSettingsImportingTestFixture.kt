// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleSettingsImportingFixtures")

package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil
import org.intellij.lang.annotations.Language
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import java.util.function.Consumer
import java.util.function.Predicate

/**
 * Adds the setup of a settings importing test: the registry key
 * [EXTERNAL_SYSTEM_CONFIGURATION_IMPORT_ENABLED] is true during the test.
 *
 * The importing fixture needs [GradleSettingsImportingTestFixture.IMPORTING_OPTIONS]:
 * ```
 * private val importingFixture = gradleImportingFixture(gradleVersion, GradleSettingsImportingTestFixture.IMPORTING_OPTIONS)
 * private val settingsFixture = importingFixture.gradleSettingsImportingFixture()
 * ```
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleSettingsImportingFixture(): TestFixture<GradleSettingsImportingTestFixture> =
  testFixture("gradleSettingsImportingFixture") {
    val importing = this@gradleSettingsImportingFixture.init()
    Registry.get(EXTERNAL_SYSTEM_CONFIGURATION_IMPORT_ENABLED).setValue(true)
    initialized(GradleSettingsImportingTestFixture(importing)) {
      Registry.get(EXTERNAL_SYSTEM_CONFIGURATION_IMPORT_ENABLED).resetToDefault()
    }
  }

/**
 * The helpers of a settings importing test: the idea-ext build scripts and the source folder assertions.
 */
class GradleSettingsImportingTestFixture internal constructor(val importing: GradleImportingTestFixture) {

  /**
   * This method prints debug information about the project.
   */
  @Suppress("unused")
  fun printProjectStructure() {
    val moduleManager = ModuleManager.getInstance(importing.project)
    for (module in moduleManager.modules) {
      println(module)
      val moduleRootManager = ModuleRootManager.getInstance(module)
      for (contentEntry in moduleRootManager.contentEntries) {
        println("content root = " + contentEntry.url)
        for (sourceFolder in contentEntry.sourceFolders) {
          println("source root = $sourceFolder")
          val packagePrefix = sourceFolder.packagePrefix
          if (packagePrefix.isEmpty()) continue
          println("package prefix = $packagePrefix")
        }
      }
    }
  }

  fun withGradleIdeaExtPlugin(@NonNls @Language("Groovy") script: String): String {
    return importing.createBuildScriptBuilder()
      .withGradleIdeaExtPlugin()
      .addPostfix(script)
      .generate()
  }

  fun assertSourceNotExists(moduleName: String, sourcePath: String) {
    val sourceFolder = importing.findSource(moduleName, sourcePath)
    assertNull(sourceFolder, "Source folder " + sourcePath + " found in module " + moduleName + "but shouldn't")
  }

  fun assertSourcePackagePrefix(moduleName: String, sourcePath: String, packagePrefix: String) {
    val sourceFolder = importing.findSource(moduleName, sourcePath)
    assertNotNull(sourceFolder, "Source folder $sourcePath not found in module $moduleName")
    assertEquals(packagePrefix, sourceFolder!!.packagePrefix)
  }

  companion object {
    /**
     * The importing hooks of a settings importing test.
     * On Gradle 6.x, the idea-ext plugin causes a deprecation warning, and the test scripts cannot remove it.
     * So the warnings are allowed before Gradle 7.0. The build scripts get no Maven repository patch.
     */
    @JvmField
    val IMPORTING_OPTIONS: Consumer<GradleImportingFixtureOptions> = Consumer { options ->
      options.isWarningsAllowed = Predicate { GradleVersionUtil.isGradleOlderThan(it.baseVersion, "7.0") }
      options.injectRepo = GradleImportingFixtureOptions.NO_REPOSITORY_PATCH
    }
  }
}

/** The registry key of `ConfigurationDataService`. The class is internal, so the key is repeated here. */
private const val EXTERNAL_SYSTEM_CONFIGURATION_IMPORT_ENABLED = "external.system.configuration.import.enabled"
