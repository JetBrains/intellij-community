// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.configurationStore.schemeManager.ROOT_CONFIG
import com.intellij.diagnostic.PluginException
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.platform.settings.SettingsController
import java.nio.file.Path

internal class TestComponentStore(configDir: Path, private val useOptionsDirectory: Boolean = false) : ComponentStoreWithExtraComponents() {
  override val serviceContainer: ComponentManagerEx
    get() = ApplicationManager.getApplication() as ComponentManagerEx

  override val storageManager = ApplicationStateStorageManager(pathMacroManager = null, service<SettingsController>())

  init {
    setPath(configDir)
  }

  override fun setPath(path: Path) {
    val appConfig = if (useOptionsDirectory) path.resolve(PathManager.OPTIONS_DIRECTORY) else path
    storageManager.setMacros(listOf(Macro(APP_CONFIG, appConfig), Macro(ROOT_CONFIG, path), Macro(StoragePathMacros.CACHE_FILE, path)))
  }

  override fun error(error: PluginException): Unit = throw error
}