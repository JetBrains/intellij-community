// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.idea.AppMode
import com.intellij.openapi.application.CustomConfigMigrationOption
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.settings.v2.impl.providers.AppLayerService
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Checks that the application layer writes no file while the config import is pending ([AppMode.isConfigImportPending]).
 * In production, `importConfigIfNeeded` in `com/intellij/platform/ide/bootstrap/config.kt` sets the flag in a headless
 * process. A test sets the flag itself and always resets it, because the tests of the module share one application.
 */
@TestApplication
class SettingsPendingConfigImportTest {
  companion object {
    private val written = SettingsKey("test.pendingConfigImport.written", default = "def")
  }

  private val app = SettingsContext.app()
  private val optionsDir get() = Path.of(PathManager.getOptionsPath())
  private val teamConfig get() = optionsDir.resolve(AppLayerService.FILE_NAME)

  /**
   * Clears the configs of the application layer and waits until the vault has seen each change of the team config.
   * A deletion reaches the vault only when a VFS refresh sees it, as a push from the watcher of the layer. Such a late
   * push replaces a value that a test keeps only in the model. The refreshes of one config run in order. So when the
   * vault shows the value of a new file, and then the default after a refresh of its deletion, no push is left.
   */
  @BeforeEach
  fun settleApplicationLayer(): Unit = runBlocking {
    clearLocalityConfigs(optionsDir, AppLayerService.FILE_NAME)
    SettingsVault.getInstance().reload(app)

    Files.createDirectories(optionsDir)
    Files.writeString(teamConfig, """{"${written.identity}": "settling"}""")
    VirtualFileManager.getInstance().refreshAndFindFileByNioPath(teamConfig)
    awaitEquals("settling") { written[app] }

    clearLocalityConfigs(optionsDir, AppLayerService.FILE_NAME)
    VirtualFileManager.getInstance().refreshAndFindFileByNioPath(optionsDir)!!.refresh(false, false)
    awaitEquals("def") { written[app] }
  }

  /**
   * Resets the flag first, so a failed test does not stop the writes of a later test. Then removes the configs that
   * the test wrote, and reloads the application layer from the disk.
   */
  @AfterEach
  fun resetConfigImportPending(): Unit = runBlocking {
    AppMode.setConfigImportPending(false)
    SettingsVault.getInstance().flush(app)
    clearLocalityConfigs(optionsDir, AppLayerService.FILE_NAME)
    SettingsVault.getInstance().reload(app)
  }

  /** The written value stays in the model of the vault until the next reload of the application layer. */
  @Test
  fun `while the config import is pending a flush returns with no file of the application layer on disk`(): Unit = runBlocking {
    AppMode.setConfigImportPending(true)

    written[app] = "unsaved"
    SettingsVault.getInstance().flush(app)

    for (name in localityConfigNames(AppLayerService.FILE_NAME)) {
      assertFalse(Files.exists(optionsDir.resolve(name))) { name }
    }
    assertEquals("unsaved", written[app])
  }

  /**
   * "Restore Default Settings" and "Import Settings" write the marker in a running IDE before the restart. The flag
   * comes only from the startup, so the marker does not stop the writes of the running process.
   */
  @Test
  fun `a marker that appears while the process runs does not stop a write`(): Unit = runBlocking {
    val configDir = PathManager.getConfigDir()
    CustomConfigMigrationOption.MergeConfigs.writeConfigMarkerFile(configDir)
    try {
      written[app] = "restarting"
      SettingsVault.getInstance().flush(app)

      assertTrue(Files.readString(teamConfig).contains("\"restarting\""))
    }
    finally {
      Files.deleteIfExists(CustomConfigMigrationOption.getCustomConfigMarkerFilePath(configDir))
    }
  }
}
