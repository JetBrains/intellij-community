// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.startup.importSettings.jb

import com.intellij.configurationStore.saveSettings
import com.intellij.ide.plugins.newui.PluginNodeModelBuilder
import com.intellij.ide.startup.importSettings.data.SettingsService
import com.intellij.ide.startup.importSettings.data.SettingsServiceImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ConfigImportHelper
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.updateSettings.impl.PluginAutoUpdateService
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceConfigMerger.importPluginUpdateSourcesIntoService
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceService
import com.intellij.openapi.updateSettings.impl.UpdateOptions
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.testFramework.plugins.PluginUpdateSourceTestUtil
import com.intellij.platform.testFramework.plugins.buildMainJar
import com.intellij.platform.testFramework.plugins.depends
import com.intellij.platform.testFramework.plugins.dependsIntellijModulesLang
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.testFramework.PlatformTestUtil.useAppConfigDir
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.function.Function
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

@TestApplication
internal class JbPluginUpdateSettingsImportTest {
  @TempDir
  lateinit var source: Path

  @Test
  fun `Plugins saves only plugin update settings and preserves them during restart reload`() = withDestinationSettings { settings ->
    writeSource(sourceSettings)
    val categories = setOf(SettingsCategory.PLUGINS)

    JbImportSpecialHandler.postProcess(source, categories)
    saveSettings(ApplicationManager.getApplication(), forceSavingAllSettings = true)

    assertImportedSettings(settings)
    val savedComponent = JDOMUtil.load(PathManager.getConfigDir().resolve(UPDATES_PATH)).getChild("component")
    assertEquals(sourceHosts, savedComponent.getChild("pluginHosts").getChildren("item").map { it.getAttributeValue("value") })
    val savedOptions = savedComponent.getChildren("option").associate { it.getAttributeValue("name") to it.getAttributeValue("value") }
    assertEquals(DESTINATION_LAST_CHECK.toString(), savedOptions["LAST_TIME_CHECKED"])
  }

  @Test
  fun `skipping Plugins preserves destination settings`() = withDestinationSettings { settings ->
    writeSource(sourceSettings)
    JbImportSpecialHandler.postProcess(source, setOf(SettingsCategory.UI))
    assertDestinationSettings(settings)
  }

  @Test
  fun `empty hosts use source defaults`() = withDestinationSettings { settings ->
    writeSource("""<application><component name="UpdatesConfigurable"><pluginHosts /></component></application>""")
    JbImportSpecialHandler.postProcess(source, setOf(SettingsCategory.PLUGINS))
    assertTrue(settings.storedPluginHosts.isEmpty())
  }

  @Test
  fun `missing or malformed source state preserves destination settings`() = withDestinationSettings { settings ->
    val categories = setOf(SettingsCategory.PLUGINS)

    JbImportSpecialHandler.postProcess(source, categories)
    assertDestinationSettings(settings)

    writeSource("<application />")
    JbImportSpecialHandler.postProcess(source, categories)
    assertDestinationSettings(settings)

    writeSource("<application><component")
    JbImportSpecialHandler.postProcess(source, categories)
    assertDestinationSettings(settings)
  }

  private fun withDestinationSettings(test: suspend (UpdateSettings) -> Unit) {
    useAppConfigDir {
      timeoutRunBlocking {
        source.resolve(PathManager.OPTIONS_DIRECTORY).createDirectories().resolve("other.xml").writeText("<application />")
        val settings = UpdateSettings.getInstance()
        val previous = settings.state
        settings.loadState(UpdateOptions().apply {
          pluginHosts.add(DESTINATION_HOST)
          lastTimeChecked = DESTINATION_LAST_CHECK
        })
        try {
          test(settings)
        }
        finally {
          val autoUpdateChanged = settings.isPluginsAutoUpdateEnabled != previous.isPluginsAutoUpdateEnabled
          settings.loadState(previous)
          if (autoUpdateChanged) {
            ApplicationManager.getApplication().getServiceIfCreated(PluginAutoUpdateService::class.java)?.onSettingsChanged()
          }
        }
      }
    }
  }

  private fun writeSource(text: String) {
    source.resolve(UPDATES_PATH).createParentDirectories().writeText(text)
  }

  private fun assertImportedSettings(settings: UpdateSettings) {
    assertEquals(sourceHosts, settings.storedPluginHosts)
    assertTrue(settings.isPluginsCheckNeeded)
    assertEquals(DESTINATION_LAST_CHECK, settings.lastTimeChecked)
  }

  private fun assertDestinationSettings(settings: UpdateSettings) {
    assertEquals(listOf(DESTINATION_HOST), settings.storedPluginHosts)
    assertTrue(settings.isPluginsCheckNeeded)
    assertEquals(DESTINATION_LAST_CHECK, settings.lastTimeChecked)
  }

  @Test
  fun `partial fallback import saves the selected plugin source without its deselected dependency`() = withLiveUpdateSources { pluginId ->
    writeUpdateSources()
    val oldPlugins = source.resolve("plugins").createDirectories()
    plugin(pluginId.idString) {
      dependsIntellijModulesLang()
      depends("dependency")
    }.buildMainJar(oldPlugins.resolve("selected.jar"))
    plugin("dependency") { dependsIntellijModulesLang() }.buildMainJar(oldPlugins.resolve("dependency.jar"))

    val destinationPlugins = source.resolve("destinationPlugins")
    withFallbackPluginImport {
      JbSettingsImporter(source, oldPlugins).installPluginsForTests(EmptyProgressIndicator(), mapOf(pluginId to null), destinationPlugins)
    }

    assertTrue(destinationPlugins.resolve("selected.jar").exists())
    assertFalse(destinationPlugins.resolve("dependency.jar").exists())
    val selectedSource = PluginUpdateSourceService.getInstance().createCustomRepositoryPluginUpdateSourceId(SELECTED_SOURCE_HOST)
    assertSavedSources(mapOf(pluginId to selectedSource))
  }

  @Test
  fun `a downloaded replacement gets the repository that supplied it`() = withLiveUpdateSources { pluginId ->
    writeUpdateSources()
    val repository = "https://download.example/plugins.xml"
    val model = PluginNodeModelBuilder(PluginId.getId("requested")).setRepositoryName(repository).build()

    importPluginUpdateSourcesIntoService(source, setOf(pluginId), downloadedPluginModels = mapOf(pluginId to model))

    val downloadedSource = PluginUpdateSourceService.getInstance().createCustomRepositoryPluginUpdateSourceId(repository)
    assertSavedSources(mapOf(pluginId to downloadedSource))
  }

  @Test
  fun `an unreadable source file still allows recording downloads`() = withLiveUpdateSources { pluginId ->
    PluginUpdateSourceTestUtil.pluginUpdateSourcesFile(source).createDirectories()
    importPluginUpdateSourcesIntoService(source, setOf(pluginId), downloadedFromMarketplacePluginIds = setOf(pluginId))

    val service = PluginUpdateSourceService.getInstance()
    assertEquals(service.createMarketplacePluginUpdateSourceId(), service.getPersistedPluginUpdateSourceId(pluginId))
  }

  private fun withFallbackPluginImport(test: () -> Unit) {
    val service = SettingsService.getInstance() as SettingsServiceImpl
    val wasPreloaded = service.pluginIdsPreloaded
    val previousBrokenPluginsFetcher = ConfigImportHelper.testBrokenPluginsFetcherStub
    val previousCompatibleUpdatesFetcher = ConfigImportHelper.testLastCompatiblePluginUpdatesFetcher
    try {
      service.pluginIdsPreloaded = false
      ConfigImportHelper.testBrokenPluginsFetcherStub = Function { null }
      ConfigImportHelper.testLastCompatiblePluginUpdatesFetcher = Function { null }
      test()
    }
    finally {
      ConfigImportHelper.testBrokenPluginsFetcherStub = previousBrokenPluginsFetcher
      ConfigImportHelper.testLastCompatiblePluginUpdatesFetcher = previousCompatibleUpdatesFetcher
      service.pluginIdsPreloaded = wasPreloaded
    }
  }

  private fun withLiveUpdateSources(test: suspend (PluginId) -> Unit) = useAppConfigDir {
    timeoutRunBlocking {
      val service = PluginUpdateSourceService.getInstance()
      val pluginId = PluginId.getId("selected")
      val previous = service.getPersistedPluginUpdateSourceId(pluginId)
      try {
        test(pluginId)
      }
      finally {
        if (previous == null) {
          service.erasePluginUpdateSourceId(pluginId)
        }
        else {
          service.setPluginUpdateSourceId(pluginId, previous)
        }
      }
    }
  }

  private suspend fun assertSavedSources(expected: Map<PluginId, PluginUpdateSource>) {
    saveSettings(ApplicationManager.getApplication(), forceSavingAllSettings = true)
    assertEquals(expected, PluginUpdateSourceTestUtil.readPluginUpdateSources(PathManager.getConfigDir()))
  }

  private fun writeUpdateSources() {
    val service = PluginUpdateSourceService.getInstance()
    PluginUpdateSourceTestUtil.writePluginUpdateSources(source, mapOf(
      PluginId.getId("selected") to service.createCustomRepositoryPluginUpdateSourceId(SELECTED_SOURCE_HOST),
      PluginId.getId("dependency") to service.createCustomRepositoryPluginUpdateSourceId("https://dependency.example"),
    ))
  }

  private companion object {
    const val UPDATES_PATH = "options/updates.xml"
    const val DESTINATION_HOST = "https://destination.example.com/plugins.xml"
    const val DESTINATION_LAST_CHECK = 42L
    const val SELECTED_SOURCE_HOST = "https://selected.example"
    val sourceHosts = listOf("https://first.example.com/plugins.xml", "https://second.example.com/plugins.xml")
    val sourceSettings = """
      <application>
        <component name="UpdatesConfigurable">
          <pluginHosts>
            <item value="${sourceHosts[0]}" />
            <item value="${sourceHosts[1]}" />
          </pluginHosts>
          <option name="LAST_TIME_CHECKED" value="99" />
        </component>
      </application>
    """.trimIndent()
  }
}