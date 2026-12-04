// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.migrations

import com.intellij.ide.plugins.DisabledPluginsState
import com.intellij.openapi.application.PluginMigrationOptions
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

private const val PYTHON_CORE_PLUGIN_ID = "PythonCore"
private const val PYTHON_PLUGIN_ID = "Pythonid"
private const val PYTHON_PRO_CAPABLE_ALIAS = "com.intellij.modules.python-pro-capable"

/** The plugins whose content modules `Pythonid` holds since 2027.1. */
private val MERGED_PLUGIN_IDS = listOf(
  PYTHON_CORE_PLUGIN_ID,
  "intellij.python.dap.plugin",
  "com.intellij.python.django",
  "com.intellij.python.pixi",
)

/**
 * Since 2027.1, `Pythonid` holds all content modules of `PythonCore`, of the Python DAP Debugger, of Django and of Pixi.
 * `PythonCore` is no longer a separate plugin: `Pythonid` declares it as an alias.
 *
 * When the old installation had one of these plugins (for example, IntelliJ IDEA 2026.3 with `PythonCore` from Marketplace),
 * the migration removes it:
 * - When the current product bundles `Pythonid`, nothing replaces the removed plugins.
 * - When the current product declares [PYTHON_PRO_CAPABLE_ALIAS], `Pythonid` replaces them.
 * - Other products keep the plugins in the lists: `Pythonid` cannot be installed there.
 *
 * If `PythonCore` was disabled in the old installation, `Pythonid` is disabled too.
 */
internal class PythonMigration271 : PluginMigration() {
  override fun migratePlugins(descriptor: PluginMigrationDescriptor) {
    val options = descriptor.options
    val plugins = descriptor.currentPluginsToMigrate + descriptor.currentPluginsToDownload
    val mergedPlugins = MERGED_PLUGIN_IDS.filter { it in plugins }
    if (mergedPlugins.isEmpty()) {
      return
    }
    val isPythonBundled = PYTHON_PLUGIN_ID in options.currentBundledPluginIds
    if (!isPythonBundled && PYTHON_PRO_CAPABLE_ALIAS !in options.currentProductAliases) {
      options.log.info("$mergedPlugins are not replaced with Pythonid: the product does not declare $PYTHON_PRO_CAPABLE_ALIAS")
      return
    }

    for (pluginId in mergedPlugins) {
      descriptor.removePlugin(pluginId)
      descriptor.removePluginToDownload(pluginId)
    }
    if (isPythonBundled) {
      options.log.info("$mergedPlugins are removed: the product bundles Pythonid")
    }
    else {
      if (PYTHON_PLUGIN_ID !in plugins) {
        descriptor.addPluginIfNeeded(PYTHON_PLUGIN_ID)
      }
      options.log.info("$mergedPlugins are replaced with Pythonid")
    }

    if (PYTHON_CORE_PLUGIN_ID in mergedPlugins && wasPythonCoreDisabled(options)) {
      descriptor.disablePlugin(PYTHON_PLUGIN_ID)
      options.log.info("Pythonid is disabled: the old installation had PythonCore disabled")
    }
  }

  /** Reads the old file directly: [DisabledPluginsState.loadDisabledPlugins] rewrites the file that it reads. */
  private fun wasPythonCoreDisabled(options: PluginMigrationOptions): Boolean {
    val disabledPlugins = options.oldConfigDir.resolve(DisabledPluginsState.DISABLED_PLUGINS_FILENAME)
    return try {
      Files.readAllLines(disabledPlugins).any { it.trim() == PYTHON_CORE_PLUGIN_ID }
    }
    catch (_: NoSuchFileException) {
      false
    }
    catch (e: IOException) {
      options.log.warn("Cannot read $disabledPlugins", e)
      false
    }
  }
}
