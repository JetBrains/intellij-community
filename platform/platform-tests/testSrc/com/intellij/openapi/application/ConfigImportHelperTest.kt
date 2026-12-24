// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.getPerOsSettingsStorageFolderName
import com.intellij.diagnostic.VMOptions
import com.intellij.ide.ConfigImportOptions
import com.intellij.ide.ConfigImportSettings
import com.intellij.ide.SpecialConfigFiles
import com.intellij.ide.plugins.DisabledPluginsState.Companion.saveDisabledPluginsAndInvalidate
import com.intellij.ide.plugins.PluginNode
import com.intellij.ide.plugins.marketplace.MarketplacePluginDownloadService
import com.intellij.ide.plugins.marketplace.utils.MarketplaceCustomizationService
import com.intellij.ide.startup.StartupActionScriptManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.impl.stores.stateStore
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.observable.util.setSystemProperty
import com.intellij.openapi.observable.util.whenDisposed
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceService
import com.intellij.openapi.updateSettings.impl.UpdateOptions
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.pluginSystem.testFramework.PluginSetTestBuilder
import com.intellij.platform.testFramework.plugins.PluginUpdateSourceTestUtil
import com.intellij.platform.testFramework.plugins.buildMainJar
import com.intellij.platform.testFramework.plugins.buildZip
import com.intellij.platform.testFramework.plugins.dependsIntellijModulesLang
import com.intellij.platform.testFramework.plugins.installAt
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.testFramework.PlatformTestUtil.useAppConfigDir
import com.intellij.testFramework.PlatformTestUtil.withSystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.http.url
import com.intellij.testFramework.replaceService
import com.intellij.util.PlatformUtils
import com.intellij.util.SystemProperties
import com.intellij.util.queryParameters
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Condition
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import java.util.function.Predicate
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readLines
import kotlin.io.path.writeLines
import kotlin.io.path.writeText

private val LOG = logger<ConfigImportHelperTest>()

@OptIn(ExperimentalPathApi::class, LowLevelLocalMachineAccess::class)
@TestApplication
class ConfigImportHelperTest {
  private val configImport by configImportFixture()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  val options = ConfigImportOptions(LOG).apply { headless = true }

  @Test fun `config directory is valid for import`() {
    PropertiesComponent.getInstance().setValue("property.ConfigImportHelperTest", true)
    try {
      useAppConfigDir {
        runBlocking { ApplicationManager.getApplication().stateStore.save(forceSavingAllSettings = true) }

        assertThat(PathManager.getConfigDir())
          .isNotEmptyDirectory()
          .satisfies(Condition(Predicate { ConfigImportHelper.isConfigDirectory(it) }, "A valid config directory"))
      }
    }
    finally {
      PropertiesComponent.getInstance().unsetValue("property.ConfigImportHelperTest")
    }
  }

  @Test fun `find pre-migration config directory`() {
    val cfg201 = configImport.createConfigDir("2020.1", modern = false)
    val newConfigPath = configImport.createConfigDir("2020.1", modern = true)
    assertThat(configImport.findConfigDirectories(newConfigPath).paths).containsExactly(cfg201)
  }

  @Test fun `find both historic and current config directories`() {
    val cfg15 = configImport.createConfigDir("15", storageTS = LocalDateTime.of(2015, 12, 1, 10, 0))
    val cfg193 = configImport.createConfigDir("2019.1", storageTS = LocalDateTime.of(2019, 11, 27, 10, 0))
    val cfg201 = configImport.createConfigDir("2020.1", storageTS = LocalDateTime.of(2020, 4, 1, 10, 0))

    val newConfigPath = configImport.createConfigDir("2020.2")
    assertThat(configImport.findConfigDirectories(newConfigPath).paths).containsExactly(cfg201, cfg193, cfg15)
  }

  @Test fun `find recent config directory`() {
    val now = LocalDateTime.now()
    val cfg201 = configImport.createConfigDir("2020.1", storageTS = now.minusSeconds(3))
    val cfg211 = configImport.createConfigDir("2021.1", storageTS = now.minusSeconds(2))
    val cfg221 = configImport.createConfigDir("2022.1", storageTS = now.minusSeconds(1))

    val newConfigPath = configImport.createConfigDir("2022.3")
    assertThat(configImport.findConfigDirectories(newConfigPath).paths).containsExactly(cfg221, cfg211, cfg201)

    configImport.writeStorageFile(cfg211, now)
    assertThat(configImport.findConfigDirectories(newConfigPath).paths).containsExactly(cfg211, cfg221, cfg201)
  }

  @Test fun `sort if no anchor files`() {
    val cfg201 = configImport.createConfigDir("2020.1")
    val cfg211 = configImport.createConfigDir("2021.1")
    val cfg221 = configImport.createConfigDir("2022.1")

    val newConfigPath = configImport.createConfigDir("2022.3")
    assertThat(configImport.findConfigDirectories(newConfigPath).paths).containsExactly(cfg221, cfg211, cfg201)
  }

  @Test fun `sort some real historic config dirs`() {
    val cfg10 = configImport.createConfigDir("10", product = "DataGrip", storageTS = LocalDateTime.of(2016, 2, 9, 17, 24))
    val cfg162 = configImport.createConfigDir("2016.2", product = "DataGrip", storageTS = LocalDateTime.of(2016, 6, 19, 16, 14))
    val cfg161 = configImport.createConfigDir("2016.1", product = "DataGrip", storageTS = LocalDateTime.of(2017, 1, 26, 20, 58))
    val cfg171 = configImport.createConfigDir("2017.1", product = "DataGrip", storageTS = LocalDateTime.of(2017, 8, 17, 23, 52))
    val cfg172 = configImport.createConfigDir("2017.2", product = "DataGrip", storageTS = LocalDateTime.of(2017, 11, 16, 22, 8))
    val cfg163 = configImport.createConfigDir("2016.3", product = "DataGrip", storageTS = LocalDateTime.of(2018, 3, 12, 16, 36))
    val cfg181 = configImport.createConfigDir("2018.1", product = "DataGrip", storageTS = LocalDateTime.of(2018, 7, 10, 17, 54))
    val cfg183 = configImport.createConfigDir("2018.3", product = "DataGrip", storageTS = LocalDateTime.of(2018, 12, 26, 18, 23))
    val cfg182 = configImport.createConfigDir("2018.2", product = "DataGrip", storageTS = LocalDateTime.of(2019, 1, 21, 14, 17))
    val cfg191 = configImport.createConfigDir("2019.1", product = "DataGrip", storageTS = LocalDateTime.of(2019, 1, 23, 7, 38))
    val cfg173 = configImport.createConfigDir("2017.3", product = "DataGrip", storageTS = LocalDateTime.of(2019, 2, 2, 8, 52))

    val newConfigPath = configImport.createConfigDir("2020.1", product = "DataGrip")
    assertThat(configImport.findConfigDirectories(newConfigPath).paths).containsExactly(
      cfg173, cfg191, cfg182, cfg183, cfg181, cfg163, cfg172, cfg171, cfg161, cfg162, cfg10)
  }

  @Test fun `find config directories of a product in the given homes`() {
    val home = configImport.newTempDir("host")
    val now = LocalDateTime.now()
    val cfg241 = home.resolve("IntelliJIdea2024.1").createDirectories().also { configImport.writeStorageFile(it, now.minusSeconds(2)) }
    val cfg243 = home.resolve("IntelliJIdea2024.3").createDirectories().also { configImport.writeStorageFile(it, now.minusSeconds(1)) }
    home.resolve("IntelliJIdea2025.1-go").createDirectories().also { configImport.writeStorageFile(it, now) }
    home.resolve("IntelliJIdeaCE2025.1").createDirectories().also { configImport.writeStorageFile(it, now) }
    home.resolve("PyCharm2025.1").createDirectories().also { configImport.writeStorageFile(it, now) }

    val prefix = ConfigImportHelper.getPrefixFromSelector("IntelliJIdea2025.1")!!
    assertThat(prefix).isEqualTo("IntelliJIdea")
    assertThat(ConfigImportHelper.findConfigDirectories(listOf(home), prefix).paths).containsExactly(cfg243, cfg241)
  }

  @Test fun `find no config directories in a missing home`() {
    val home = configImport.newTempDir("host").resolve("missing")
    assertThat(ConfigImportHelper.findConfigDirectories(listOf(home), "IntelliJIdea").paths).isEmpty()
  }

  @Test fun `set keymap - old version`() {
    doKeyMapTest("2016.4", isMigrationExpected = true)
    doKeyMapTest("2019.1", isMigrationExpected = true)
  }

  @Test fun `set keymap - new version`() {
    doKeyMapTest("2019.2", isMigrationExpected = false)
    doKeyMapTest("2019.3", isMigrationExpected = false)
  }

  private fun doKeyMapTest(version: String, isMigrationExpected: Boolean) {
    assumeTrue(OS.CURRENT == OS.macOS, "macOS-only")

    val oldConfigDir = configImport.createConfigDir(version, product = "DataGrip")
    val newConfigDir = configImport.createConfigDir("2019.2", product = "DataGrip")
    ConfigImportHelper.setKeymapIfNeeded(oldConfigDir, newConfigDir, LOG)

    val optionFile = newConfigDir.resolve("${PathManager.OPTIONS_DIRECTORY}/${getPerOsSettingsStorageFolderName()}/keymap.xml")
    if (isMigrationExpected) {
      assertThat(optionFile).usingCharset(StandardCharsets.UTF_8).hasContent("""
        <application>
          <component name="KeymapManager">
            <active_keymap name="Mac OS X" />
          </component>
        </application>
      """.trimIndent())
    }
    else {
      assertThat(optionFile).doesNotExist()
    }
  }

  @Test fun `filtering unwanted files`() {
    val oldConfigDir = configImport.createConfigDir("2021.2")
    val newConfigDir = configImport.createConfigDir("2021.3")

    val jdkFile = oldConfigDir.resolve("${ApplicationNamesInfo.getInstance().scriptName}.jdk").apply { writeText("...") }
    val migrationOptionFile = CustomConfigMigrationOption.getCustomConfigMarkerFilePath(oldConfigDir).createFile()
    val lockFile = oldConfigDir.resolve(SpecialConfigFiles.LOCK_FILE).apply { writeText("...") }
    val otherFile =oldConfigDir.resolve("other.xml").apply { writeText("...") }

    configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(newConfigDir.resolve(jdkFile.fileName)).doesNotExist()
    assertThat(newConfigDir.resolve(migrationOptionFile.fileName)).doesNotExist()
    assertThat(newConfigDir.resolve(lockFile.fileName)).doesNotExist()
    assertThat(newConfigDir.resolve(otherFile.fileName)).hasSameBinaryContentAs(otherFile)
  }

  @Test fun `migration files are not imported`() {
    val oldConfigDir = configImport.createConfigDir("2026.3")
    val newConfigDir = configImport.createConfigDir("2027.1")

    val stateFile = oldConfigDir.resolve("migration.json").apply { writeText("{}") }
    val contentFile = oldConfigDir.resolve("migration-redirect.json").apply { writeText("{}") }
    val otherFile = oldConfigDir.resolve("other.xml").apply { writeText("...") }

    configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(newConfigDir.resolve(stateFile.fileName)).doesNotExist()
    assertThat(newConfigDir.resolve(contentFile.fileName)).doesNotExist()
    assertThat(newConfigDir.resolve(otherFile.fileName)).hasSameBinaryContentAs(otherFile)
  }

  @Test fun `nested files should be passed to the settings filter`() {
    val oldConfigDir = configImport.createConfigDir("2022.3")
    val newConfigDir = configImport.createConfigDir("2023.1")

    val subdir = oldConfigDir.resolve("subdir").createDirectories()
    listOf(
      subdir.resolve("file1.txt"),
      subdir.resolve("file2.txt")
    ).forEach { it.writeLines(listOf("...")) }

    options.importSettings = object : ConfigImportSettings {
      override fun shouldSkipPath(path: Path) = path.endsWith("file1.txt")
    }
    configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(newConfigDir.resolve("subdir")).isDirectory()
    assertThat(newConfigDir.resolve("subdir/file1.txt")).doesNotExist()
    assertThat(newConfigDir.resolve("subdir/file2.txt")).isRegularFile()
  }

  @Test fun `migrate plugins to empty directory`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    plugin("my-plugin") { dependsIntellijModulesLang() }.buildMainJar(oldPluginsDir.resolve("my-plugin.jar"))

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")
    val result = configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(result.copiedPluginIds()).containsExactly(PluginId.getId("my-plugin"))
    assertThat(result.downloadedPluginIds()).isEmpty()
    assertThat(result.installedPendingPluginIds()).isEmpty()
    assertThat(newPluginsDir).isDirectoryContaining { it.name == "my-plugin.jar" }
  }

  @Test fun `reports only copied plugin IDs`() {
    val oldPluginsDir = configImport.newTempDir("oldPlugins")
    plugin("jar-plugin") {}.installAt(oldPluginsDir)
    val directoryPluginPath = oldPluginsDir.resolve("directory-plugin/lib/directory-plugin.jar")
    plugin("directory-plugin") {}.buildMainJar(directoryPluginPath)
    val discovered = PluginSetTestBuilder.fromPath(oldPluginsDir).discoverPluginDescriptors()
    assertThat(discovered.map { it.pluginId.idString }).containsExactlyInAnyOrder("jar-plugin", "directory-plugin")
    val pluginWithoutPath = PluginNode(PluginId.getId("plugin-without-path"))
    val newPluginsDir = configImport.newTempDir("newConfig").resolve("plugins")

    val copiedIds = HashSet<PluginId>()
    ConfigImportHelper.migratePlugins(newPluginsDir, discovered + pluginWithoutPath, LOG, copiedIds)

    assertThat(copiedIds).containsExactlyInAnyOrder(PluginId.getId("jar-plugin"), PluginId.getId("directory-plugin"))
    assertThat(newPluginsDir.resolve("jar-plugin.jar")).hasSameBinaryContentAs(oldPluginsDir.resolve("jar-plugin.jar"))
    assertThat(newPluginsDir.resolve("directory-plugin/lib/directory-plugin.jar")).hasSameBinaryContentAs(directoryPluginPath)
  }

  @Test fun `reports the plugin IDs copied before a failure`() {
    val oldPluginsDir = configImport.newTempDir("oldPlugins")
    plugin("a-plugin") {}.installAt(oldPluginsDir)
    plugin("b-plugin") {}.installAt(oldPluginsDir)
    val discovered = PluginSetTestBuilder.fromPath(oldPluginsDir).discoverPluginDescriptors().sortedBy { it.pluginId.idString }
    val newPluginsDir = configImport.newTempDir("newConfig").resolve("plugins")
    // the destination already holds a file with the name of the second jar, so the copy of that jar fails
    newPluginsDir.createDirectories().resolve("b-plugin.jar").writeText("")

    val copiedIds = HashSet<PluginId>()
    assertThrows<FileAlreadyExistsException> { ConfigImportHelper.migratePlugins(newPluginsDir, discovered, LOG, copiedIds) }

    assertThat(copiedIds).containsExactly(PluginId.getId("a-plugin"))
    assertThat(newPluginsDir.resolve("a-plugin.jar")).hasSameBinaryContentAs(oldPluginsDir.resolve("a-plugin.jar"))
  }

  @Test fun `report plugins copied during recursive migration`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    plugin("copied-plugin") { dependsIntellijModulesLang() }.buildMainJar(oldPluginsDir.resolve("copied.jar"))
    oldPluginsDir.resolve("loose.txt").writeText("copied without a descriptor")
    oldPluginsDir.resolve("existing-plugin").createDirectories()

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins").createDirectories()
    val existingPluginLib = newPluginsDir.resolve("existing-plugin/lib").createDirectories()
    plugin("existing-plugin") { dependsIntellijModulesLang() }.buildMainJar(existingPluginLib.resolve("existing.jar"))

    Thread.currentThread().interrupt()
    val result = try {
      ConfigImportHelper.migratePlugins(oldPluginsDir, oldConfigDir, newPluginsDir, newConfigDir, options, emptySet())
    }
    finally {
      Thread.interrupted()
    }

    assertThat(result.copiedPluginIds()).containsExactly(PluginId.getId("copied-plugin"))
    assertThat(result.downloadedPluginIds()).isEmpty()
    assertThat(result.installedPendingPluginIds()).isEmpty()
    assertThat(newPluginsDir.resolve("loose.txt")).hasContent("copied without a descriptor")
  }

  @Test fun `download incompatible plugin`() {
    val marketplaceSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    val newConfigDir = importIncompatiblePlugin(marketplaceSource)

    assertThat(newConfigDir.resolve("plugins")).isDirectoryContaining { it.name == "my-plugin-new.jar" }
    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(newConfigDir))
      .containsExactlyEntriesOf(mapOf(PluginId.getId("my-plugin") to marketplaceSource))
  }

  @Test fun `download an incompatible plugin with a custom entry in JetBrains Client`() {
    val customSource = customUpdateSource()
    setSystemProperty(PlatformUtils.PLATFORM_PREFIX_KEY, PlatformUtils.JETBRAINS_CLIENT_PREFIX, testRootDisposable)

    val newConfigDir = importIncompatiblePlugin(customSource)

    assertThat(newConfigDir.resolve("plugins")).isDirectoryContaining { it.name == "my-plugin-new.jar" }
  }

  @Test fun `download an incompatible plugin with a custom entry when the filter key is off`() {
    Registry.get("platform.limit.plugin.update.source.by.configured.one").setValue(false, testRootDisposable)

    val newConfigDir = importIncompatiblePlugin(customUpdateSource())

    assertThat(newConfigDir.resolve("plugins")).isDirectoryContaining { it.name == "my-plugin-new.jar" }
  }

  @Test fun `copy an incompatible plugin that has no Marketplace entry`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    for (id in listOf("custom", "unknown")) {
      plugin(id) {
        dependsIntellijModulesLang()
        untilBuild = "193.1"
      }.buildMainJar(oldPluginsDir.resolve("$id.jar"))
    }
    val customSource = customUpdateSource()
    PluginUpdateSourceTestUtil.writePluginUpdateSources(oldConfigDir, customSource, "custom")

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")
    val downloads = AtomicInteger()
    options.compatibleBuildNumber = BuildNumber.fromString("201.1")
    options.downloadService = object : MarketplacePluginDownloadService() {
      override fun downloadPlugin(pluginUrl: String, indicator: ProgressIndicator?): Path {
        downloads.incrementAndGet()
        throw IOException("404")
      }
    }

    val result = configImport.doImport(oldConfigDir, newConfigDir, options)

    val customId = PluginId.getId("custom")
    assertThat(result.copiedPluginIds()).containsExactlyInAnyOrder(customId, PluginId.getId("unknown"))
    assertThat(result.downloadedPluginIds()).isEmpty()
    assertThat(downloads).hasValue(0)
    assertThat(newPluginsDir.listDirectoryEntries())
      .containsExactlyInAnyOrder(newPluginsDir.resolve("custom.jar"), newPluginsDir.resolve("unknown.jar"))
    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(newConfigDir)).containsExactlyEntriesOf(mapOf(customId to customSource))
  }

  /**
   * Imports an old config that has the plugin `my-plugin` with the update source [source].
   * The plugin is incompatible with the new build, and Marketplace gives a compatible version in `my-plugin-new.jar`.
   * Returns the new config directory.
   */
  private fun importIncompatiblePlugin(source: PluginUpdateSource): Path {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    plugin("my-plugin") {
      dependsIntellijModulesLang()
      untilBuild = "193.1"
    }.buildMainJar(oldPluginsDir.resolve("my-plugin.jar"))
    PluginUpdateSourceTestUtil.writePluginUpdateSources(oldConfigDir, source, "my-plugin")

    val newConfigDir = configImport.newTempDir("newConfig")
    Registry.get("marketplace.certificate.signature.check").setValue(false, testRootDisposable) // skip verifying plugin certificates
    options.compatibleBuildNumber = BuildNumber.fromString("201.1")
    options.downloadService = object : MarketplacePluginDownloadService() {
      override fun downloadPlugin(pluginUrl: String, indicator: ProgressIndicator?): Path {
        val path = configImport.newTempDir("pluginTemp").resolve("my-plugin-new.jar")
        plugin("my-plugin") { dependsIntellijModulesLang() }.buildMainJar(path)
        return path
      }
    }

    configImport.doImport(oldConfigDir, newConfigDir, options)
    return newConfigDir
  }

  private fun customUpdateSource(): PluginUpdateSource =
    PluginUpdateSourceService.getInstance().createCustomRepositoryPluginUpdateSourceId("https://old.example.com/plugins.xml")

  private fun writeMarketplaceSource(configDir: Path, vararg pluginIds: String) {
    val source = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    PluginUpdateSourceTestUtil.writePluginUpdateSources(configDir, source, *pluginIds)
  }

  @Test fun `keep incompatible plugin if can't download compatible`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    plugin("my-plugin") {
      dependsIntellijModulesLang()
      untilBuild = "193.1"
    }.buildMainJar(oldPluginsDir.resolve("my-plugin.jar"))
    writeMarketplaceSource(oldConfigDir, "my-plugin")

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    options.compatibleBuildNumber = BuildNumber.fromString("201.1")
    options.downloadService = object : MarketplacePluginDownloadService() {
      override fun downloadPlugin(pluginUrl: String, indicator: ProgressIndicator?) = throw IOException("404")
    }
    val result = configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(result.copiedPluginIds()).containsExactly(PluginId.getId("my-plugin"))
    assertThat(result.downloadedPluginIds()).isEmpty()
    assertThat(newPluginsDir).isDirectoryContaining { it.name == "my-plugin.jar" }
  }

  @Test fun `skip bundled plugins`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    val oldBundledPluginsDir = configImport.newTempDir("oldBundled")
    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.1" }.buildMainJar(oldBundledPluginsDir.resolve("my-plugin-bundled.jar"))
    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.0" }.buildMainJar(oldPluginsDir.resolve("my-plugin.jar"))
    plugin("my-plugin") {
      dependsIntellijModulesLang()
      version = "2.0"
      untilBuild = "193.1"
    }.buildMainJar(oldPluginsDir.resolve("my-plugin-incompatible.jar"))

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    options.bundledPluginPath = oldBundledPluginsDir
    options.compatibleBuildNumber = BuildNumber.fromString("201.1")
    ConfigImportHelper.testLastCompatiblePluginUpdatesFetcher = Function { pluginIds ->
      assertThat(pluginIds).doesNotContain(PluginId.getId("my-plugin"))
      null
    }
    configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(newPluginsDir).doesNotExist()
  }

  @Test fun `skip broken plugins`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.0" }.buildMainJar(oldPluginsDir.resolve("my-plugin.jar"))
    writeMarketplaceSource(oldConfigDir, "my-plugin")

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    ConfigImportHelper.testBrokenPluginsFetcherStub = Function { mapOf(PluginId.getId("my-plugin") to setOf("1.0")) }
    configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(newPluginsDir).doesNotExist()
  }

  @Test fun `copy a broken plugin that has no Marketplace entry`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    val customId = PluginId.getId("custom")
    val unknownId = PluginId.getId("unknown")
    for (id in listOf(customId, unknownId)) {
      plugin(id.idString) { dependsIntellijModulesLang(); version = "1.0" }.buildMainJar(oldPluginsDir.resolve("${id.idString}.jar"))
    }
    val customSource = customUpdateSource()
    PluginUpdateSourceTestUtil.writePluginUpdateSources(oldConfigDir, customSource, "custom")

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    ConfigImportHelper.testBrokenPluginsFetcherStub = Function { mapOf(customId to setOf("1.0"), unknownId to setOf("1.0")) }
    val result = configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(result.copiedPluginIds()).containsExactlyInAnyOrder(customId, unknownId)
    assertThat(result.downloadedPluginIds()).isEmpty()
    assertThat(newPluginsDir.listDirectoryEntries())
      .containsExactlyInAnyOrder(newPluginsDir.resolve("custom.jar"), newPluginsDir.resolve("unknown.jar"))
    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(newConfigDir)).containsExactlyEntriesOf(mapOf(customId to customSource))
  }

  @Test fun `skip pending upgrades`() {
    val oldConfigDir = configImport.newTempDir("old/config")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    val oldPluginsTempDir = configImport.newTempDir("old/system/plugins")

    val tempPath = oldPluginsTempDir.resolve("my-plugin.jar")
    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.1" }.buildMainJar(tempPath)

    val commands = listOf(StartupActionScriptManager.CopyCommand(tempPath, oldPluginsDir.resolve("my-plugin-1.1.jar")))
    StartupActionScriptManager.saveActionScript(commands, oldPluginsTempDir.resolve(StartupActionScriptManager.ACTION_SCRIPT_FILE))

    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.0" }.buildMainJar(oldPluginsDir.resolve("my-plugin-1.0.jar"))

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    val result = configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(result.copiedPluginIds()).isEmpty()
    assertThat(result.downloadedPluginIds()).isEmpty()
    assertThat(result.installedPendingPluginIds()).containsExactly(PluginId.getId("my-plugin"))
    assertThat(newPluginsDir)
      .isDirectoryContaining { it.name == "my-plugin-1.1.jar" }
      .isDirectoryNotContaining { it.name == "my-plugin-1.0.jar" }
  }

  @Test fun `do not download updates for plugins with pending updates`() {
    val oldConfigDir = configImport.newTempDir("old/config")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    val oldPluginsTempDir = configImport.newTempDir("old/system/plugins")

    val tempPath = oldPluginsTempDir.resolve("my-plugin.jar")
    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.1" }.buildMainJar(tempPath)

    val commands = listOf(StartupActionScriptManager.CopyCommand(tempPath, oldPluginsDir.resolve("my-plugin-1.1.jar")))
    StartupActionScriptManager.saveActionScript(commands, oldPluginsTempDir.resolve(StartupActionScriptManager.ACTION_SCRIPT_FILE))

    plugin("my-plugin") {
      dependsIntellijModulesLang()
      version = "1.0"
      untilBuild = "193.1"
    }.buildMainJar(oldPluginsDir.resolve("my-plugin-1.0.jar"))
    writeMarketplaceSource(oldConfigDir, "my-plugin")

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    options.compatibleBuildNumber = BuildNumber.fromString("201.1")
    options.downloadService = object : MarketplacePluginDownloadService() {
      override fun downloadPlugin(pluginUrl: String, indicator: ProgressIndicator?) =
        throw AssertionError("No file download should be requested")
    }
    configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(newPluginsDir)
      .isDirectoryContaining { it.name == "my-plugin-1.1.jar" }
      .isDirectoryNotContaining { it.name == "my-plugin-1.0.jar" }
  }

  @Test fun `skip pending upgrades for plugin zips`() {
    val oldConfigDir = configImport.newTempDir("old/config")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    val oldPluginsTempDir = configImport.newTempDir("old/system/plugins")

    val tempPath = oldPluginsTempDir.resolve("my-plugin.zip")
    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.1" }.buildZip(tempPath)

    val commands = listOf(StartupActionScriptManager.UnzipCommand(tempPath, oldPluginsDir))
    StartupActionScriptManager.saveActionScript(commands, oldPluginsTempDir.resolve(StartupActionScriptManager.ACTION_SCRIPT_FILE))

    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.0" }.buildMainJar(oldPluginsDir.resolve("my-plugin-1.0.jar"))

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    val result = configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(result.copiedPluginIds()).isEmpty()
    assertThat(result.installedPendingPluginIds()).containsExactly(PluginId.getId("my-plugin"))
    assertThat(newPluginsDir)
      .isDirectoryContaining { it.name == "my-plugin" && it.isDirectory() }
      .isDirectoryNotContaining { it.name == "my-plugin-1.0.jar" }
  }

  @Test fun `report pending installs that remain in an existing plugins directory`() {
    val oldConfigDir = configImport.newTempDir("old/config")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    val oldPluginsTempDir = configImport.newTempDir("old/system/plugins")

    fun pendingJar(id: String): Path =
      oldPluginsTempDir.resolve("$id.jar").also { plugin(id) { dependsIntellijModulesLang() }.buildMainJar(it) }

    val removedPlugin = oldPluginsDir.resolve("removed.jar")
    val commands = listOf(
      StartupActionScriptManager.CopyCommand(pendingJar("installed"), oldPluginsDir.resolve("installed.jar")),
      StartupActionScriptManager.CopyCommand(pendingJar("ignored"), oldConfigDir.resolve("ignored.jar")),
      StartupActionScriptManager.CopyCommand(pendingJar("removed"), removedPlugin),
      StartupActionScriptManager.DeleteCommand(removedPlugin),
    )
    StartupActionScriptManager.saveActionScript(commands, oldPluginsTempDir.resolve(StartupActionScriptManager.ACTION_SCRIPT_FILE))
    val repository = "https://old.example.com/plugins.xml"
    val source = PluginUpdateSourceService.getInstance().createCustomRepositoryPluginUpdateSourceId(repository)
    PluginUpdateSourceTestUtil.writePluginUpdateSources(oldConfigDir, source, "installed", "ignored", "removed")

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins").createDirectories()
    newPluginsDir.resolve("existing.txt").createFile()

    val result = configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(result.installedPendingPluginIds()).containsExactly(PluginId.getId("installed"))
    assertThat(result.copiedPluginIds()).isEmpty()
    assertThat(newPluginsDir.listDirectoryEntries()).containsExactlyInAnyOrder(
      newPluginsDir.resolve("existing.txt"), newPluginsDir.resolve("installed.jar")
    )
    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(newConfigDir))
      .containsExactlyEntriesOf(mapOf(PluginId.getId("installed") to source))
  }

  @Test fun `do not migrate plugins to existing directory`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    val oldPluginZip = oldPluginsDir.resolve("old-plugin.zip").createFile()

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins").createDirectories()
    val newPluginZip = newPluginsDir.resolve("new-plugin.zip").createFile()

    configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(newPluginsDir)
      .isDirectoryContaining { it.fileName == newPluginZip.fileName }
      .isDirectoryNotContaining { it.fileName == oldPluginZip.fileName }
  }

  @Test fun `filtering custom VM options`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val outlaws = listOf(
      "-XX:MaxJavaStackTraceDepth=-1", "-Xverify:none", "-noverify", "-agentlib:yjpagent=opts", "-agentpath:/path/to/lib-yjpagent.so=opts"
    )
    oldConfigDir.resolve(VMOptions.getFileName()).writeLines(outlaws)
    val newConfigDir = configImport.newTempDir("newConfig")

    configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(newConfigDir.resolve(VMOptions.getFileName())).hasContent("-XX:MaxJavaStackTraceDepth=10000")
  }

  @Test fun `de-duplicating custom VM options`() {
    val platformOptions = listOf("-Xms128m", "-Xmx750m", "-XX:ReservedCodeCacheSize=512m", "-XX:+UseG1GC")
    val userOptions = listOf("-Xms512m", "-Xmx2g", "-XX:ReservedCodeCacheSize=240m", "-XX:+UseZGC")
    val commonOptions = listOf(
      "-XX:SoftRefLRUPolicyMSPerMB=50", "-XX:CICompilerCount=2", "-XX:+HeapDumpOnOutOfMemoryError", "-XX:-OmitStackTraceInFastThrow",
      "-ea", "-Dsun.io.useCanonCaches=false", "-Djdk.http.auth.tunneling.disabledSchemes=\"\"", "-Djdk.attach.allowAttachSelf=true",
      "-Djdk.module.illegalAccess.silent=true", "-Dkotlinx.coroutines.debug=off")

    configImport.fs.getPath(VMOptions.getPlatformOptionsFile().toString())
      .createParentDirectories()
      .writeLines(platformOptions + commonOptions)

    val oldConfigDir = configImport.createConfigDir("2021.2")
    oldConfigDir.resolve(VMOptions.getFileName()).writeLines(userOptions + commonOptions)
    val newConfigDir = configImport.createConfigDir("2021.3")

    configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(newConfigDir.resolve(VMOptions.getFileName())).hasContent("-Xms512m\n-Xmx2g\n-XX:+UseZGC")
  }

  @Test fun `filtering FLS VM option when importing from CE`() {
    val oldICConfigDir = configImport.createConfigDir(version = "2025.2", product = "IdeaIC")
    val oldIUConfigDir = configImport.createConfigDir(version = "2025.2", product = "IntelliJIdea")
    listOf(oldICConfigDir, oldIUConfigDir).forEach {
      it.resolve(VMOptions.getFileName())
        .createParentDirectories()
        .writeLines(listOf("-Dsome.random.properrty=xyz", "-DJETBRAINS_LICENSE_SERVER=host.domain"))
    }

    val newConfigDir = configImport.createConfigDir(version = "2025.3")
    val importedFile = newConfigDir.resolve(VMOptions.getFileName())

    newConfigDir.apply { deleteRecursively() }.createDirectories()
    configImport.doImport(oldICConfigDir, newConfigDir, options)
    assertThat(importedFile).content().doesNotContain("JETBRAINS_LICENSE_SERVER")

    newConfigDir.apply { deleteRecursively() }.createDirectories()
    configImport.doImport(oldIUConfigDir, newConfigDir, options)
    assertThat(importedFile).content().contains("JETBRAINS_LICENSE_SERVER")
  }

  @Test fun `finding related directories`() {
    fun populate(config: Path, plugins: Path?, system: Path?, logs: Path?) {
      configImport.writeStorageFile(config, LocalDateTime.now())
      plugins?.createDirectories()
      system?.createDirectories()
      logs?.createDirectories()
    }

    val cfg191 = configImport.createConfigDir("2019.1")
    populate(cfg191, null, null, null)
    if (OS.CURRENT != OS.macOS) {
      cfg191.resolveSibling("some_file.txt").writeText("...")
    }

    val cfg192 = configImport.createConfigDir("2019.2")
    populate(cfg192, null, null, null)
    val expected192 = when (OS.CURRENT) {
      OS.macOS -> listOf(cfg192)
      else -> listOf(cfg192.parent)
    }

    val cfg193 = configImport.createConfigDir("2019.3")
    val plugins193 = when (OS.CURRENT) {
      OS.macOS -> cfg193.parent.resolveSibling("Application Support").resolve(cfg193.fileName)
      else -> cfg193.resolve("plugins")
    }
    val sys193 = when (OS.CURRENT) {
      OS.macOS -> cfg193.parent.resolveSibling("Caches").resolve(cfg193.fileName)
      else -> cfg193.resolveSibling("system")
    }
    val logs193 = when (OS.CURRENT) {
      OS.macOS -> cfg193.parent.resolveSibling("Logs").resolve(cfg193.fileName)
      else -> sys193.resolve("logs")
    }
    populate(cfg193, plugins193, sys193, logs193)
    val expected193 = when (OS.CURRENT) {
      OS.macOS -> listOf(cfg193, sys193, plugins193, logs193)
      else -> listOf(cfg193.parent)
    }
    val cachesAndLogs193 = when (OS.CURRENT) {
      OS.macOS -> listOf(sys193, logs193)
      else -> listOf(sys193)
    }

    val cfg201 = configImport.createConfigDir("2020.1")
    populate(cfg201, null, null, null)

    val cfg202 = configImport.createConfigDir("2020.2")
    val sys202 = cfg202.fileSystem.getPath(PathManager.getDefaultSystemPathFor(cfg202.name))
    populate(cfg202, null, sys202, null)

    val cfg203 = configImport.createConfigDir("2020.3")
    val sys203 = cfg203.fileSystem.getPath(PathManager.getDefaultSystemPathFor(cfg203.name))
    val plugins203 = cfg203.fileSystem.getPath(PathManager.getDefaultPluginPathFor(cfg203.name))
    val logs203 = cfg203.fileSystem.getPath(PathManager.getDefaultLogPathFor(cfg203.name))
    populate(cfg203, plugins203, sys203, logs203)
    val expected203 = when (OS.CURRENT) {
      OS.Windows -> listOf(cfg203, sys203)
      OS.macOS -> listOf(cfg203, sys203, logs203)
      else -> listOf(cfg203, sys203, plugins203)
    }
    val cachesAndLogs203 = when {
      OS.CURRENT == OS.macOS -> listOf(sys203, logs203)
      else -> listOf(sys203)
    }

    val current = configImport.createConfigDir("2021.2")
    val result = configImport.findConfigDirectories(current)
    assertThat(result.paths).containsExactlyInAnyOrder(cfg191, cfg192, cfg193, cfg201, cfg202, cfg203)

    val related = result.paths.map { result.findRelatedDirectories(it, false) }
    assertThat(related).containsExactlyInAnyOrder(
      listOf(cfg191), expected192, expected193, listOf(cfg201), listOf(cfg202, sys202), expected203)

    val cachesAndLogs = result.paths.map { result.findRelatedDirectories(it, true) }.filter { it.isNotEmpty() }
    assertThat(cachesAndLogs).containsExactlyInAnyOrder(
      cachesAndLogs193, listOf(sys202), cachesAndLogs203)
  }

  @Test fun `default project directory is excluded`() {
    val defaultProjectPath = "${SystemProperties.getUserHome()}/PhpstormProjects"
    configImport.fs.getPath(defaultProjectPath).createDirectories()
    val current = configImport.createConfigDir("2021.2", product = "PhpStorm")
    assertThat(configImport.findConfigDirectories(current).paths).isEmpty()
  }

  @Test fun `suffix-less directories are excluded`() {
    configImport.createConfigDir(product = "Rider", version = "", modern = true)
    val current = configImport.createConfigDir(product = "Rider", version = "2022.1")
    assertThat(configImport.findConfigDirectories(current).paths).isEmpty()
  }

  @Test fun `suffix-less directories are excluded case-insensitively`() {
    configImport.createConfigDir(product = "RIDER", version = "", modern = true)
    val current = configImport.createConfigDir(product = "Rider", version = "2022.1")
    assertThat(configImport.findConfigDirectories(current).paths).isEmpty()
  }

  @Test fun `non-versioned directories are excluded_Rider`() {
    configImport.createConfigDir(product = "RiderFlow", version = "", modern = true)
    configImport.createConfigDir(product = "RiderRemoteDebugger", version = "", modern = true)
    val current = configImport.createConfigDir(product = "Rider", version = "2023.2")
    assertThat(configImport.findConfigDirectories(current).paths).isEmpty()
  }

  @Test fun `non-versioned directories are excluded_CLion`() {
    configImport.createConfigDir(product = ".clion-vcpkg", version = "", modern = false) // was created at the user dir by older versions
    configImport.createConfigDir(product = "CLionNova", version = "2023.2", modern = true) // "CLion" + RADLER_SUFFIX = "CLionNova"
    val current = configImport.createConfigDir(product = "CLion", version = "2023.2")
    assertThat(configImport.findConfigDirectories(current).paths).isEmpty()
  }

  @Test fun `flavor directories of the same product are excluded`() {
    configImport.createConfigDir(product = "UnifiedIde", version = "2027.1-go")
    configImport.createConfigDir(product = "UnifiedIde", version = "2027.1-rust")
    val cfg271 = configImport.createConfigDir(product = "UnifiedIde", version = "2027.1")
    val current = configImport.createConfigDir(product = "UnifiedIde", version = "2027.2")
    assertThat(configImport.findConfigDirectories(current).paths).containsExactly(cfg271)
  }

  @Test fun `the old selector of a renamed product is an import candidate`() {
    val old271 = configImport.createConfigDir(product = "JetBrainsLight", version = "2027.1")
    val current = configImport.createConfigDir(product = "UnifiedIde", version = "2027.1")
    val settings = object : ConfigImportSettings {
      override fun getEditionsToImportFrom(): List<String> = listOf("JetBrainsLight")
    }
    assertThat(ConfigImportHelper.findConfigDirectories(current, settings, emptyList()).paths).containsExactly(old271)
  }

  @Test fun `merging VM options`() {
    val oldConfigDir = configImport.createConfigDir(version = "2023.1")
    val oldVmOptionsFile = oldConfigDir.resolve(VMOptions.getFileName()).writeLines(listOf("-Xmx4g", "-Dsome.prop=old.val"))
    val newConfigDir = configImport.createConfigDir(version = "2023.2")
    val newVmOptionsFile = newConfigDir.resolve(VMOptions.getFileName()).writeLines(listOf("-Xmx2048m", "-Dsome.prop=new.val"))
    options.mergeVmOptions = true

    configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(newVmOptionsFile.readLines()).containsExactly("-Xmx4g", "-Dsome.prop=new.val")

    oldVmOptionsFile.writeLines(listOf("-Xmx1g"))
    newVmOptionsFile.writeLines(listOf("-Xmx2048m", "-Dunique.prop=some.val"))

    configImport.doImport(oldConfigDir, newConfigDir, options)
    assertThat(newVmOptionsFile.readLines()).containsExactly("-Xmx2048m", "-Dunique.prop=some.val")
  }

  @TestFor(issues = ["IDEA-341860"])
  @Test fun `don't ask for VM options restart, if they are actual`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    oldConfigDir.resolve(PathManager.OPTIONS_DIRECTORY + '/' + StoragePathMacros.NON_ROAMABLE_FILE)
      .createParentDirectories()
      .writeLines(listOf("a-a-a-a"))
    oldConfigDir.resolve(VMOptions.getFileName()).writeLines(listOf("-Xmx2048m", "-Dsome.prop=old.val"))

    val newConfigDir = configImport.newTempDir("newConfig")
    val newVmOptionsFile = newConfigDir.resolve(VMOptions.getFileName()).writeLines(listOf("-Xmx3G", "-Dsome.prop=new.val"))

    newConfigDir.fileSystem.getPath(VMOptions.getPlatformOptionsFile().toString())
      .createParentDirectories()
      .writeLines(listOf("-Xmx2048m", "-Dsome.another.prop=another.val"))

    CustomConfigMigrationOption.MigrateFromCustomPlace(oldConfigDir).writeConfigMarkerFile(newConfigDir)
    ConfigImportHelper.importConfigsTo(newConfigDir, emptyList())
    assertThat(newVmOptionsFile.readLines()).containsExactly("-Xmx3G", "-Dsome.prop=new.val")
  }

  @Test fun `finding inherited directory`() {
    val oldConfigDir = configImport.createConfigDir("2025.2", storageTS = LocalDateTime.now())
    val newConfigDir = configImport.newTempDir("newConfig")

    assertThat(configImport.findInheritedDirectory(newConfigDir, null)).isNull()
    assertThat(configImport.findInheritedDirectory(newConfigDir, newConfigDir.toString())).isNull()
    assertThat(configImport.findInheritedDirectory(newConfigDir, newConfigDir.resolveSibling("_missing").toString())).isNull()

    assertThat(configImport.findInheritedDirectory(newConfigDir, oldConfigDir.toString())).isEqualTo(oldConfigDir)
  }

  @Test fun `automatic import`() {
    val oldConfigDir = configImport.createConfigDir("2025.2", storageTS = LocalDateTime.now())
    val markerFile = createTempFile(oldConfigDir.resolve(PathManager.OPTIONS_DIRECTORY), "test.", ".xml")
    val newConfigDir = configImport.createConfigDir(version = "2025.3")

    withSystemProperty<RuntimeException>(PathManager.PROPERTY_CONFIG_PATH, null) {
      ConfigImportHelper.importConfigsTo(newConfigDir, emptyList())
    }

    assertThat(newConfigDir.resolve(PathManager.OPTIONS_DIRECTORY)).isDirectoryContaining { it.name == markerFile.name }
  }

  @Test fun `skipping automatic import into custom directory`() {
    configImport.createConfigDir("2025.2", storageTS = LocalDateTime.now())
    val newConfigDir = configImport.createConfigDir(version = "", modern = true, product = "newConfig")

    withSystemProperty<RuntimeException>(PathManager.PROPERTY_CONFIG_PATH, newConfigDir.toString()) {
      ConfigImportHelper.importConfigsTo(newConfigDir, emptyList())
    }

    assertThat(newConfigDir).isEmptyDirectory
  }

  @Test fun `skipping automatic import from an old directory`() {
    configImport.createConfigDir("2024.2", storageTS = LocalDateTime.now().minusYears(1))
    val newConfigDir = configImport.createConfigDir(version = "2025.3")

    withSystemProperty<RuntimeException>(PathManager.PROPERTY_CONFIG_PATH, null) {
      ConfigImportHelper.importConfigsTo(newConfigDir, emptyList())
    }

    assertThat(newConfigDir).isEmptyDirectory
  }

  @Test fun `uses broken plugins from marketplace by default`() {
    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()
    plugin("my-plugin") { dependsIntellijModulesLang(); version = "1.0" }.buildMainJar(oldPluginsDir.resolve("my-plugin.jar"))
    plugin("my-plugin-2") { dependsIntellijModulesLang(); version = "1.0" }.buildMainJar(oldPluginsDir.resolve("my-plugin-2.jar"))
    writeMarketplaceSource(oldConfigDir, "my-plugin")

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")

    val brokenPluginsDownloaded = AtomicInteger()
    val server = createTestServer(testRootDisposable)
    server.createContext("/files/brokenPlugins.json") { handler ->
      brokenPluginsDownloaded.incrementAndGet()
      handler.sendResponseHeaders(200, 0)
      handler.responseBody.writer().use {
        it.write("""
          [{"id": "my-plugin", "version": "1.0", "since": "999.0", "until": "999.0", "originalSince": "1.0", "originalUntil": "999.9999"},
          {"id": "my-plugin-2", "version": "1.0", "since": "200.0", "until": "203.0", "originalSince": "1.0", "originalUntil": "999.9999"}]
        """.trimIndent())
      }
    }
    ApplicationManager.getApplication().replaceService(MarketplaceCustomizationService::class.java, object : MarketplaceCustomizationService {
      override fun usesJetBrainsPluginRepository(): Boolean = true
      override fun getPluginManagerUrl(): String = server.url
      override fun getPluginDownloadUrl(): String = server.url + "/404"
      override fun getPluginsListUrl(): String  = throw AssertionError("unexpected")
      override fun getPluginHomepageUrl(pluginId: PluginId): String  = throw AssertionError("unexpected")
    }, testRootDisposable)

    configImport.unsetMarketplaceStub() // enable marketplace fetching
    val options = ConfigImportOptions(LOG).apply {
      headless = true
      compatibleBuildNumber = BuildNumber.fromString("201.1")
    }
    configImport.doImport(oldConfigDir, newConfigDir, options)

    assertThat(brokenPluginsDownloaded).hasValue(1)
    assertThat(newPluginsDir).exists()
      .isDirectoryContaining { it.name == "my-plugin-2.jar" }
      .isDirectoryNotContaining { it.name == "my-plugin.jar" }
  }

  @Test fun `update only incompatible plugins`(): Unit = updatePlugins(updateIncompatibleOnly = true)

  @Test fun `update all plugins`(): Unit = updatePlugins(updateIncompatibleOnly = false)

  @Test fun `full configuration copy preserves custom plugin repository hosts`() {
    val source = configImport.newTempDir("source")
    val destination = configImport.newTempDir("destination")
    val updatesPath = "${PathManager.OPTIONS_DIRECTORY}/updates.xml"
    source.resolve(updatesPath).createParentDirectories().writeText("""
      <application>
        <component name="UpdatesConfigurable">
          <pluginHosts>
            <item value="https://first.example.com/plugins.xml" />
            <item value="https://second.example.com/plugins.xml" />
          </pluginHosts>
        </component>
      </application>
    """.trimIndent())

    configImport.doImport(source, destination, options)

    val state = JDOMUtil.load(destination.resolve(updatesPath)).getChild("component").deserialize(UpdateOptions::class.java)
    assertThat(state.pluginHosts).containsExactly("https://first.example.com/plugins.xml", "https://second.example.com/plugins.xml")
  }

  private fun updatePlugins(updateIncompatibleOnly: Boolean) {
    // com.intellij.openapi.application.ConfigImportHelper.UPDATE_INCOMPATIBLE_PLUGINS_PROPERTY
    setSystemProperty("idea.config.import.update.incompatible.plugins.only", updateIncompatibleOnly.toString(), testRootDisposable)

    val oldConfigDir = configImport.newTempDir("oldConfig")
    val oldPluginsDir = oldConfigDir.resolve("plugins").createDirectories()

    fun spec(id: String, version: String) = plugin(id) { dependsIntellijModulesLang(); this@plugin.version = version }
    spec("marketplace-broken", "1.0").buildMainJar(oldPluginsDir.resolve("marketplace-broken.jar"))
    spec("marketplace-update", "1.0").buildMainJar(oldPluginsDir.resolve("marketplace-update.jar"))
    spec("custom-same-version", "1.0").buildMainJar(oldPluginsDir.resolve("custom-same-version.jar"))
    spec("marketplace-disabled", "1.0").buildMainJar(oldPluginsDir.resolve("marketplace-disabled.jar"))
    spec("custom-update", "1.0").buildMainJar(oldPluginsDir.resolve("custom-update.jar"))
    spec("no-entry-update", "1.0").buildMainJar(oldPluginsDir.resolve("no-entry-update.jar"))
    val sourceService = PluginUpdateSourceService.getInstance()
    val oldCustomSource = customUpdateSource()
    val oldMarketplaceSource = sourceService.createMarketplacePluginUpdateSourceId()
    PluginUpdateSourceTestUtil.writePluginUpdateSources(oldConfigDir, mapOf(
      PluginId.getId("marketplace-broken") to oldMarketplaceSource,
      PluginId.getId("marketplace-update") to oldMarketplaceSource,
      PluginId.getId("marketplace-disabled") to oldMarketplaceSource,
      PluginId.getId("custom-same-version") to oldCustomSource,
      PluginId.getId("custom-update") to oldCustomSource,
      PluginId.getId("new-config-entry") to oldCustomSource,
    ))

    val repoDir = configImport.newTempDir("repo")
    spec("marketplace-broken", "1.1").buildMainJar(repoDir.resolve("marketplace-broken.jar"))
    spec("marketplace-update", "1.1").buildMainJar(repoDir.resolve("marketplace-update.jar"))
    spec("marketplace-disabled", "1.1").buildMainJar(repoDir.resolve("marketplace-disabled.jar"))
    spec("custom-update", "1.1").buildMainJar(repoDir.resolve("custom-update.jar"))
    spec("no-entry-update", "1.1").buildMainJar(repoDir.resolve("no-entry-update.jar"))

    saveDisabledPluginsAndInvalidate(oldConfigDir, listOf("marketplace-disabled"))

    val newConfigDir = configImport.newTempDir("newConfig")
    val newPluginsDir = newConfigDir.resolve("plugins")
    val newConfigRepository = "https://destination.example.com/plugins.xml"
    val newConfigSource = sourceService.createCustomRepositoryPluginUpdateSourceId(newConfigRepository)
    PluginUpdateSourceTestUtil.writePluginUpdateSources(newConfigDir, newConfigSource, "new-config-entry")

    val updateRequests = AtomicInteger()
    val metadataRequests = AtomicInteger()
    val server = createTestServer(testRootDisposable)
    val downloadUrl = server.url.trimEnd('/') + "/download"
    server.createContext("/files/brokenPlugins.json") { handler ->
      handler.sendResponseHeaders(200, 0)
      handler.responseBody.writer().use {
        it.write("""
          [{"id": "marketplace-broken", "version": "1.0", "since": "999.0", "until": "999.0", "originalSince": "1.0", "originalUntil": "999.9999"},
          {"id": "marketplace-broken", "version": "1.1", "since": "999.0", "until": "999.0", "originalSince": "1.0", "originalUntil": "999.9999"}]
        """.trimIndent())
      }
    }
    server.createContext("/api/search/updates/compatible") { handler ->
      updateRequests.incrementAndGet()
      handler.sendResponseHeaders(200, 0)
      handler.responseBody.writer().use {
        it.write("""
          [
            {"id": "1001", "pluginId": "101", "pluginXmlId": "marketplace-update", "version": "1.1"},
            {"id": "1002", "pluginId": "102", "pluginXmlId": "marketplace-disabled", "version": "1.1"},
            {"id": "1003", "pluginId": "103", "pluginXmlId": "custom-same-version", "version": "1.0"},
            {"id": "1004", "pluginId": "104", "pluginXmlId": "custom-update", "version": "1.1"},
            {"id": "1005", "pluginId": "105", "pluginXmlId": "no-entry-update", "version": "1.1"}
          ]
        """.trimIndent())
      }
    }
    server.createContext("/files/") { handler ->
      metadataRequests.incrementAndGet()
      handler.sendResponseHeaders(404, -1)
      handler.close()
    }
    server.createContext("/download") { handler ->
      val id = handler.requestURI.queryParameters["id"]!!
      if (id == "marketplace-broken") {
        handler.sendResponseHeaders(404, -1) // incompatible
        return@createContext
      }
      val content = repoDir.resolve("${id}.jar").readBytes()
      handler.responseHeaders.add("Content-Disposition", "attachment; filename=${id}.jar")
      handler.sendResponseHeaders(200, content.size.toLong())
      handler.responseBody.use {
        it.write(content)
      }
    }
    ApplicationManager.getApplication().replaceService(
      MarketplaceCustomizationService::class.java,
      object : MarketplaceCustomizationService {
        override fun usesJetBrainsPluginRepository(): Boolean = true
        override fun getPluginManagerUrl(): String = server.url
        override fun getPluginDownloadUrl(): String = downloadUrl
        override fun getPluginsListUrl(): String = throw AssertionError("unexpected")
        override fun getPluginHomepageUrl(pluginId: PluginId): String = throw AssertionError("unexpected")
      },
      testRootDisposable
    )
    val newMarketplaceSource = sourceService.createMarketplacePluginUpdateSourceId() // the host of this source is the test server

    configImport.unsetMarketplaceStub() // enable marketplace fetching
    val options = ConfigImportOptions(LOG).apply {
      headless = true
      compatibleBuildNumber = BuildNumber.fromString("201.1")
    }
    val result = configImport.doImport(oldConfigDir, newConfigDir, options)

    val migratedIds = setOf(PluginId.getId("custom-same-version"), PluginId.getId("custom-update"), PluginId.getId("no-entry-update"))
    val updatedIds = setOf(PluginId.getId("marketplace-update"), PluginId.getId("marketplace-disabled"))
    assertThat(result.copiedPluginIds()).isEqualTo(if (updateIncompatibleOnly) updatedIds + migratedIds else migratedIds)
    assertThat(result.downloadedPluginIds()).isEqualTo(if (updateIncompatibleOnly) emptySet() else updatedIds)
    assertThat(updateRequests).hasValue(if (updateIncompatibleOnly) 0 else 1)
    assertThat(metadataRequests).hasValue(0)
    assertThat(newPluginsDir).exists()
    assertThat(newPluginsDir.listDirectoryEntries()).containsExactlyInAnyOrder(
      newPluginsDir.resolve("marketplace-update.jar"), newPluginsDir.resolve("marketplace-disabled.jar"),
      newPluginsDir.resolve("custom-same-version.jar"), newPluginsDir.resolve("custom-update.jar"),
      newPluginsDir.resolve("no-entry-update.jar"),
    )
    val updatedJarsDir = if (updateIncompatibleOnly) oldPluginsDir else repoDir
    assertThat(newPluginsDir.resolve("marketplace-update.jar")).hasSameBinaryContentAs(updatedJarsDir.resolve("marketplace-update.jar"))
    assertThat(newPluginsDir.resolve("marketplace-disabled.jar")).hasSameBinaryContentAs(updatedJarsDir.resolve("marketplace-disabled.jar"))
    for (id in migratedIds) {
      val jar = "${id.idString}.jar"
      assertThat(newPluginsDir.resolve(jar)).hasSameBinaryContentAs(oldPluginsDir.resolve(jar))
    }

    val replacementSource = if (updateIncompatibleOnly) oldMarketplaceSource else newMarketplaceSource
    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(newConfigDir)).containsExactlyInAnyOrderEntriesOf(mapOf(
      PluginId.getId("marketplace-update") to replacementSource,
      PluginId.getId("marketplace-disabled") to replacementSource,
      PluginId.getId("custom-same-version") to oldCustomSource,
      PluginId.getId("custom-update") to oldCustomSource,
      PluginId.getId("new-config-entry") to newConfigSource,
    ))
  }

  private fun createTestServer(disposable: Disposable): HttpServer {
    val server = HttpServer.create()!!
    server.bind(InetSocketAddress(0), 1)
    server.start()
    disposable.whenDisposed { server.stop(0) }
    return server
  }
}
