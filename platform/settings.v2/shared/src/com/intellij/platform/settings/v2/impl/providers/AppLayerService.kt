// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.impl.providers

// @spec ../../../../../../../../../spec/file-layers.spec.md

import com.intellij.idea.AppMode
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.vfs.WatchRoots
import com.intellij.platform.settings.v2.LayerData
import com.intellij.platform.settings.v2.LayerLocality
import com.intellij.platform.settings.v2.LayerProvider
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.impl.AppSettingsContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path

/**
 * Backs the writable application layer, stored in `app.settings.json` and its locality files in the config `options`
 * directory (next to `jdk.table.xml`), applied to the application context. The layer has the team and the
 * environmental locality, but no local one (ADR 0149). It watches its files from the start, also a file that is still
 * missing. The vault persists its writes through [writeData] after a debounce (ADR 0061). A file is created on its
 * first write (ADR 0152).
 *
 * While the config import is pending ([AppMode.isConfigImportPending]), the service writes no file (ADR 00MG3C). The
 * vault keeps a written value in its model until the next reload of the application layer.
 */
@Service(Service.Level.APP)
internal class AppLayerService(scope: CoroutineScope) : BaseLayerService(scope) {
  override val providerClass: Class<out LayerProvider> = AppLayerProvider::class.java

  private val appContext = AppSettingsContext

  override val localities: List<LayerLocality> = listOf(LayerLocality.TEAM, LayerLocality.ENVIRONMENTAL)

  init {
    scope.launch {
      watchOptionsDirectory()
      for (locality in localities) {
        watchConfigFile(this@AppLayerService, configFile(locality)) { refresh(appContext, locality) }
      }
    }
  }

  override suspend fun read(storageContext: SettingsContext, locality: LayerLocality, preferVfsContent: Boolean): MapValue =
    withContext(Dispatchers.IO) { JsonConfigFile.read(configFile(locality), preferVfsContent) }

  override suspend fun write(storageContext: SettingsContext, locality: LayerLocality, data: MapValue) {
    if (AppMode.isConfigImportPending()) {
      LOG.debug { "Skipping the write of the '$locality' application settings: the config import is pending" }
      return
    }
    withContext(Dispatchers.IO) { JsonConfigFile.write(configFile(locality), data) }
  }

  override fun availableLocalities(context: SettingsContext): Set<LayerLocality> =
    if (context.realContext !is AppSettingsContext) emptySet() else localities.toSet()

  override suspend fun requestData(scopeContext: SettingsContext): List<LayerData> =
    if (scopeContext.realContext is AppSettingsContext) load(appContext) else emptyList()

  /**
   * Registers the config `options` directory as a flat watch root. No project root covers the directory, so without
   * the root the native file watcher does not report an external edit of a config file, and a VFS refresh skips the
   * file.
   *
   * The root stays until the application ends, as this service does. A removal of the root at the disposal of the
   * service would come after the file watcher stops, and the watcher then fails.
   */
  private fun watchOptionsDirectory() {
    WatchRoots.getInstance().watch(PathManager.getOptionsDir(), false)
  }

  private fun configFile(locality: LayerLocality): Path = PathManager.getOptionsDir().resolve(localityFileName(FILE_NAME, locality))

  companion object {
    private val LOG = logger<AppLayerService>()

    const val FILE_NAME: String = "app.settings.json"

    fun getInstance(): AppLayerService = service()
  }
}
