// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.PluginId
import java.nio.file.Path

/**
 * With [dryRun], a migration only edits the lists and writes no file.
 *
 * [currentProductAliases] are the plugin aliases (`<module value="..."/>`) of the core plugin of the current product, like
 * `com.intellij.modules.python-pro-capable`. The set is empty when they are unknown.
 *
 * [currentBundledPluginIds] are the IDs of the plugins that the current product bundles. The set is empty when they are unknown.
 */
@Suppress("UNUSED_PARAMETER")
internal class PluginMigrationOptions(
  val previousVersion: String?,
  val currentProductVersion: String,
  val newConfigDir: Path,
  val oldConfigDir: Path,
  val pluginsToMigrate: MutableList<IdeaPluginDescriptor>,
  val pluginsToDownload: MutableList<IdeaPluginDescriptor>,
  val pluginsToDisable: MutableList<PluginId>,
  val log: Logger,
  val dryRun: Boolean,
  val currentProductAliases: Set<String> = emptySet(),
  val currentBundledPluginIds: Set<String> = emptySet(),
)
