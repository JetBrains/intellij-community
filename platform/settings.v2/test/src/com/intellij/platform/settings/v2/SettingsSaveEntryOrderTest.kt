// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.settings.v2.impl.providers.AppLayerService
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Checks that a save of the application layer keeps the order of the entries that `app.settings.json` holds, at the
 * top level and inside a map value. The order of a map exists only for a stable save. A user can write the config in
 * any order, and a change of one value must change only that value in the file.
 */
@TestApplication
class SettingsSaveEntryOrderTest {
  companion object {
    private val theme = SettingsKey("test.saveEntryOrder.theme", default = "def")
    private val fonts = SettingsKey("test.saveEntryOrder.fonts", default = emptyMap(), serializer = StringSerializer.mapOf())

    private val userFonts = buildJsonObject {
      put("terminal", "Mono")
      put("editor", "Sans")
      put("console", "Serif")
      put("zen", "Fira")
      put("browser", "Arial")
    }

    private val userConfig = buildJsonObject {
      put("test.saveEntryOrder.zulu", "z")
      put(theme.identity, "dark")
      put("test.saveEntryOrder.alpha", "a")
      put("test.saveEntryOrder.kilo", "k")
      put(fonts.identity, userFonts)
      put("test.saveEntryOrder.echo", "e")
      put("test.saveEntryOrder.bravo", "b")
      put("test.saveEntryOrder.yankee", "y")
      put("test.saveEntryOrder.charlie", "c")
      put("test.saveEntryOrder.hotel", "h")
    }
  }

  private val app = SettingsContext.app()
  private val optionsDir get() = Path.of(PathManager.getOptionsPath())
  private val teamConfig get() = optionsDir.resolve(AppLayerService.FILE_NAME)

  @AfterEach
  fun clearApplicationLayer(): Unit = runBlocking {
    SettingsVault.getInstance().flush(app)
    clearLocalityConfigs(optionsDir, AppLayerService.FILE_NAME)
    SettingsVault.getInstance().reload(app)
  }

  @Test
  fun `a save changes only the written values and keeps the order of the entries in the file`(): Unit = runBlocking {
    clearLocalityConfigs(optionsDir, AppLayerService.FILE_NAME)
    SettingsVault.getInstance().reload(app)
    Files.createDirectories(optionsDir)
    Files.writeString(teamConfig, userConfig.toString())
    // An earlier test can leave a stale VFS record of the file, and the find then does no refresh.
    VfsUtil.markDirtyAndRefresh(false, false, false, VirtualFileManager.getInstance().refreshAndFindFileByNioPath(teamConfig))
    awaitEquals("dark") { theme[app] }

    theme[app] = "light"
    fonts[app] = fonts[app] + ("console" to "Courier")
    SettingsVault.getInstance().flush(app)

    val expectedFonts = JsonObject(userFonts + ("console" to JsonPrimitive("Courier")))
    val expected = JsonObject(userConfig + (theme.identity to JsonPrimitive("light")) + (fonts.identity to expectedFonts))
    val saved = Json.parseToJsonElement(Files.readString(teamConfig)).jsonObject
    assertEquals(expected.keys.toList(), saved.keys.toList(), "the order of the top-level entries")
    assertEquals(expectedFonts.keys.toList(), saved.getValue(fonts.identity).jsonObject.keys.toList(), "the order of the entries of the map value")
    assertEquals(expected, saved)
  }
}
