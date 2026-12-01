// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.ide.ConfigImportOptions
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.rules.InMemoryFsExtension
import com.intellij.util.SystemProperties
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.lang.invoke.MethodHandles
import java.nio.file.FileSystem
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.function.Function
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

/**
 * Creates a [ConfigImportTestFixture].
 * It is the JUnit 5 replacement of the JUnit 4 base [ConfigImportHelperBaseTest].
 *
 * Declare the result as an instance property, so that each test gets its own fixture.
 * The test class needs `@TestApplication`.
 *
 * Before each test, the fixture:
 * - skips the test when the [ConfigImportHelper.IMPORT_FROM_ENV_VAR] environment variable is set,
 * - sets `ConfigImportHelper.isUnitTestMode`,
 * - creates an in-memory file system for the current OS, with the test name,
 * - stubs the Marketplace fetchers of broken plugins and of plugin updates, so that the import uses the broken plugins of the distribution.
 *
 * After each test, the fixture resets the Marketplace stubs and closes the in-memory file system.
 */
@TestOnly
fun configImportFixture(): TestFixture<ConfigImportTestFixture> = testFixture("configImportFixture") { context ->
  assumeTrue(isImportFromEnvVarUnset()) { IMPORT_FROM_ENV_VAR_MESSAGE }
  enforceConfigImportTestMode()
  val memoryFs = InMemoryFsExtension(OS.CURRENT)
  memoryFs.beforeEach(context.extensionContext)
  setConfigImportMarketplaceStub()
  initialized(ConfigImportTestFixture { memoryFs.fs }) {
    try {
      unsetConfigImportMarketplaceStub()
    }
    finally {
      memoryFs.afterEach(context.extensionContext)
    }
  }
}

/**
 * Config import helpers for a JUnit 5 test on an in-memory file system.
 *
 * Create it with [configImportFixture].
 */
@TestOnly
@OptIn(LowLevelLocalMachineAccess::class)
class ConfigImportTestFixture internal constructor(private val fsProvider: () -> FileSystem) {
  /** The in-memory file system of the current test. */
  val fs: FileSystem
    get() = fsProvider()

  /** Creates the directory `/_temp/<name>` in [fs]. */
  fun newTempDir(name: String): Path =
    fs.getPath("_temp", name).toAbsolutePath().createDirectories()

  /**
   * Creates in [fs] the default config directory of [product] [version].
   * A directory that is not [modern] has the pre-2020.1 location.
   * With [storageTS], the directory gets a storage file with this modification time.
   */
  fun createConfigDir(version: String, modern: Boolean = version >= "2020.1", product: String = "IntelliJIdea", storageTS: LocalDateTime? = null): Path {
    val path = when {
      modern -> PathManager.getDefaultConfigPathFor("${product}${version}")
      OS.CURRENT == OS.macOS -> "${SystemProperties.getUserHome()}/Library/Preferences/${product}${version}"
      else -> "${SystemProperties.getUserHome()}/.${product}${version}/config"
    }
    val dir = fs.getPath(path).normalize().createDirectories()
    if (storageTS != null) writeStorageFile(dir, storageTS)
    return dir
  }

  /** Writes the non-roamable storage file of [configDir] with the modification time [lastModified]. */
  fun writeStorageFile(configDir: Path, lastModified: LocalDateTime) {
    configDir.resolve("${PathManager.OPTIONS_DIRECTORY}/${StoragePathMacros.NON_ROAMABLE_FILE}")
      .createParentDirectories()
      .apply {
        writeText("<application/>")
        setLastModifiedTime(FileTime.from(lastModified.toInstant(ZoneOffset.UTC)))
      }
  }

  /** Imports [oldConfigDir] into [newConfigDir], with the `plugins` subdirectories as the plugin directories. */
  fun doImport(oldConfigDir: Path, newConfigDir: Path, importOptions: ConfigImportOptions) {
    val oldPluginsDir = oldConfigDir.resolve("plugins")
    val newPluginsDir = newConfigDir.resolve("plugins")
    ConfigImportHelper.doImport(oldConfigDir, newConfigDir, null, oldPluginsDir, newPluginsDir, importOptions)
  }

  /** Calls [ConfigImportHelper.findInheritedDirectory] with the custom import settings of the current product. */
  fun findInheritedDirectory(newConfigPath: Path, inheritedPath: String?): Path? =
    ConfigImportHelper.findInheritedDirectory(newConfigPath, inheritedPath, ConfigImportHelper.findCustomConfigImportSettings(), emptyList(), thisLogger())

  /** Calls [ConfigImportHelper.findConfigDirectories] with the custom import settings of the current product. */
  fun findConfigDirectories(newConfigPath: Path): ConfigImportHelper.ConfigDirsSearchResult =
    ConfigImportHelper.findConfigDirectories(newConfigPath, ConfigImportHelper.findCustomConfigImportSettings(), emptyList())

  /**
   * Removes the Marketplace stubs, so that the import fetches the broken plugins and the plugin updates.
   * The fixture resets the stubs after the test.
   */
  fun unsetMarketplaceStub() {
    unsetConfigImportMarketplaceStub()
  }
}

internal const val IMPORT_FROM_ENV_VAR_MESSAGE: String =
  "'${ConfigImportHelper.IMPORT_FROM_ENV_VAR}' might affect tests. Please quit the IDE and open it again (don't use File | Restart)"

internal fun isImportFromEnvVarUnset(): Boolean = System.getenv(ConfigImportHelper.IMPORT_FROM_ENV_VAR) == null

internal fun enforceConfigImportTestMode() {
  MethodHandles.privateLookupIn(ConfigImportHelper::class.java, MethodHandles.lookup())
    .findStaticSetter(ConfigImportHelper::class.java, "isUnitTestMode", Boolean::class.java)
    .invoke(true)
}

internal fun setConfigImportMarketplaceStub() {
  assert(ConfigImportHelper.testBrokenPluginsFetcherStub == null)
  ConfigImportHelper.testBrokenPluginsFetcherStub = Function { null } // using broken plugins from the distribution
  assert(ConfigImportHelper.testLastCompatiblePluginUpdatesFetcher == null)
  ConfigImportHelper.testLastCompatiblePluginUpdatesFetcher = Function { null }
}

internal fun unsetConfigImportMarketplaceStub() {
  ConfigImportHelper.testBrokenPluginsFetcherStub = null
  ConfigImportHelper.testLastCompatiblePluginUpdatesFetcher = null
}
