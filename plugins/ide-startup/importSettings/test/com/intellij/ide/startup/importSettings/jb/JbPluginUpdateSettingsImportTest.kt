// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.startup.importSettings.jb

import com.intellij.configurationStore.saveSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.updateSettings.impl.PluginAutoUpdateService
import com.intellij.openapi.updateSettings.impl.UpdateOptions
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.PlatformTestUtil.useAppConfigDir
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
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

  private companion object {
    const val UPDATES_PATH = "options/updates.xml"
    const val DESTINATION_HOST = "https://destination.example.com/plugins.xml"
    const val DESTINATION_LAST_CHECK = 42L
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