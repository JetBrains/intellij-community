// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.migrations

import com.intellij.ide.plugins.DisabledPluginsState
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.PluginNode
import com.intellij.openapi.application.PluginMigrationOptions
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeLines

private const val PYTHON_CORE_PLUGIN_ID = "PythonCore"
private const val PYTHON_PLUGIN_ID = "Pythonid"
private const val PYTHON_DAP_PLUGIN_ID = "intellij.python.dap.plugin"
private const val DJANGO_PLUGIN_ID = "com.intellij.python.django"
private const val PIXI_PLUGIN_ID = "com.intellij.python.pixi"
private const val OTHER_PLUGIN_ID = "org.example.other"
private val PRO_CAPABLE_ALIASES = setOf("com.intellij.modules.java-capable", "com.intellij.modules.python-pro-capable")

internal class PythonMigration271Test {
  @TempDir
  lateinit var configRoot: Path

  @Test
  fun `replaces a migrated PythonCore with Pythonid in a pro-capable product`() {
    val options = migrate(pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID), plugin(OTHER_PLUGIN_ID)))
    assertThat(ids(options.pluginsToMigrate)).containsExactly(OTHER_PLUGIN_ID)
    assertThat(ids(options.pluginsToDownload)).containsExactly(PYTHON_PLUGIN_ID)
    assertThat(options.pluginsToDisable).isEmpty()
  }

  @Test
  fun `replaces a downloaded PythonCore with Pythonid in a pro-capable product`() {
    val options = migrate(pluginsToDownload = listOf(plugin(PYTHON_CORE_PLUGIN_ID)))
    assertThat(ids(options.pluginsToMigrate)).isEmpty()
    assertThat(ids(options.pluginsToDownload)).containsExactly(PYTHON_PLUGIN_ID)
  }

  @Test
  fun `adds no second Pythonid when the old installation had both plugins`() {
    val options = migrate(pluginsToDownload = listOf(plugin(PYTHON_CORE_PLUGIN_ID), plugin(PYTHON_PLUGIN_ID)))
    assertThat(ids(options.pluginsToDownload)).containsExactly(PYTHON_PLUGIN_ID)
  }

  @Test
  fun `keeps a migrated Pythonid when the old installation had both plugins`() {
    val options = migrate(pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID), plugin(PYTHON_PLUGIN_ID)))
    assertThat(ids(options.pluginsToMigrate)).containsExactly(PYTHON_PLUGIN_ID)
    assertThat(ids(options.pluginsToDownload)).isEmpty()
  }

  @Test
  fun `disables Pythonid when the old installation had PythonCore disabled`() {
    val options = migrate(
      pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID)),
      oldDisabledPlugins = listOf(OTHER_PLUGIN_ID, " $PYTHON_CORE_PLUGIN_ID "),
    )
    assertThat(ids(options.pluginsToDownload)).containsExactly(PYTHON_PLUGIN_ID)
    assertThat(options.pluginsToDisable).containsExactly(PluginId.getId(PYTHON_PLUGIN_ID))
  }

  @Test
  fun `keeps PythonCore in a product that is not pro-capable`() {
    val options = migrate(
      pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID)),
      currentProductAliases = setOf("com.intellij.modules.python-core-capable"),
    )
    assertThat(ids(options.pluginsToMigrate)).containsExactly(PYTHON_CORE_PLUGIN_ID)
    assertThat(ids(options.pluginsToDownload)).isEmpty()
  }

  @Test
  fun `replaces the merged DAP, Django and Pixi plugins with Pythonid in a pro-capable product`() {
    val options = migrate(
      pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID), plugin(DJANGO_PLUGIN_ID), plugin(OTHER_PLUGIN_ID)),
      pluginsToDownload = listOf(plugin(PYTHON_DAP_PLUGIN_ID), plugin(PIXI_PLUGIN_ID)),
    )
    assertThat(ids(options.pluginsToMigrate)).containsExactly(OTHER_PLUGIN_ID)
    assertThat(ids(options.pluginsToDownload)).containsExactly(PYTHON_PLUGIN_ID)
    assertThat(options.pluginsToDisable).isEmpty()
  }

  @Test
  fun `disables no Pythonid when the old installation had only a merged plugin other than PythonCore disabled`() {
    val options = migrate(
      pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID), plugin(PYTHON_DAP_PLUGIN_ID)),
      oldDisabledPlugins = listOf(PYTHON_DAP_PLUGIN_ID),
    )
    assertThat(ids(options.pluginsToDownload)).containsExactly(PYTHON_PLUGIN_ID)
    assertThat(options.pluginsToDisable).isEmpty()
  }

  @Test
  fun `removes the merged plugins and downloads no Pythonid when the product bundles Pythonid`() {
    val options = migrate(
      pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID), plugin(OTHER_PLUGIN_ID)),
      pluginsToDownload = listOf(plugin(PYTHON_DAP_PLUGIN_ID)),
      currentProductAliases = setOf("com.intellij.modules.python-core-capable"),
      currentBundledPluginIds = setOf(PYTHON_PLUGIN_ID),
    )
    assertThat(ids(options.pluginsToMigrate)).containsExactly(OTHER_PLUGIN_ID)
    assertThat(ids(options.pluginsToDownload)).isEmpty()
  }

  @Test
  fun `disables a bundled Pythonid when the old installation had PythonCore disabled`() {
    val options = migrate(
      pluginsToMigrate = listOf(plugin(PYTHON_CORE_PLUGIN_ID)),
      oldDisabledPlugins = listOf(PYTHON_CORE_PLUGIN_ID),
      currentBundledPluginIds = setOf(PYTHON_PLUGIN_ID),
    )
    assertThat(ids(options.pluginsToDownload)).isEmpty()
    assertThat(options.pluginsToDisable).containsExactly(PluginId.getId(PYTHON_PLUGIN_ID))
  }

  @Test
  fun `adds no Pythonid when the old installation had no PythonCore`() {
    val options = migrate(pluginsToMigrate = listOf(plugin(OTHER_PLUGIN_ID)))
    assertThat(ids(options.pluginsToMigrate)).containsExactly(OTHER_PLUGIN_ID)
    assertThat(ids(options.pluginsToDownload)).isEmpty()
  }

  private fun migrate(
    pluginsToMigrate: List<IdeaPluginDescriptor> = emptyList(),
    pluginsToDownload: List<IdeaPluginDescriptor> = emptyList(),
    oldDisabledPlugins: List<String>? = null,
    currentProductAliases: Set<String> = PRO_CAPABLE_ALIASES,
    currentBundledPluginIds: Set<String> = emptySet(),
  ): PluginMigrationOptions {
    val oldConfigDir = configRoot.resolve("IntelliJIdea2026.3").createDirectories()
    if (oldDisabledPlugins != null) {
      oldConfigDir.resolve(DisabledPluginsState.DISABLED_PLUGINS_FILENAME).writeLines(oldDisabledPlugins)
    }
    val options = PluginMigrationOptions(
      previousVersion = "2026.3",
      currentProductVersion = "2027.1",
      newConfigDir = configRoot.resolve("IntelliJIdea2027.1").createDirectories(),
      oldConfigDir = oldConfigDir,
      pluginsToMigrate = pluginsToMigrate.toMutableList(),
      pluginsToDownload = pluginsToDownload.toMutableList(),
      pluginsToDisable = mutableListOf(),
      log = logger<PythonMigration271Test>(),
      dryRun = false,
      currentProductAliases = currentProductAliases,
      currentBundledPluginIds = currentBundledPluginIds,
    )
    PythonMigration271().migratePlugins(options)
    return options
  }

  private fun plugin(id: String): IdeaPluginDescriptor = PluginNode(PluginId.getId(id))

  private fun ids(plugins: List<IdeaPluginDescriptor>): List<String> = plugins.map { it.pluginId.idString }
}
