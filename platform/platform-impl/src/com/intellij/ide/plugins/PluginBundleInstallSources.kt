// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.plugins.api.PluginDto
import com.intellij.ide.plugins.api.PluginDtoDescriptorWrapper
import com.intellij.ide.plugins.marketplace.MarketplaceRequests
import com.intellij.ide.plugins.newui.PluginNodeModelBuilderFactory
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.updateSettings.impl.PluginDownloader
import com.intellij.openapi.util.BuildNumber
import java.io.IOException

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal interface PluginBundleInstallSources {
  /** A null URL denotes Marketplace. */
  val repositoryUrls: List<String?>
  fun findPlugins(repositoryUrl: String?, ids: Set<PluginId>): List<PluginUiModel>
  fun findModuleOwner(moduleName: String): PluginId?
}

internal class RepositoryBundleInstallSources(
  private val build: BuildNumber,
  private val indicator: ProgressIndicator?,
) : PluginBundleInstallSources {
  override val repositoryUrls: List<String?> by lazy { RepositoryHelper.getPluginHosts() }
  private val customPlugins = HashMap<String, Map<PluginId, PluginUiModel>>()
  private val marketplacePlugins = HashMap<PluginId, PluginUiModel?>()
  private val moduleOwners = HashMap<String, PluginId?>()

  @Synchronized
  override fun findPlugins(repositoryUrl: String?, ids: Set<PluginId>): List<PluginUiModel> {
    if (ids.isEmpty()) return emptyList()
    if (repositoryUrl != null) {
      val plugins = customPlugins.getOrPut(repositoryUrl) { loadCustomPlugins(repositoryUrl) }
      return ids.mapNotNull(plugins::get)
    }

    val unknownIds = ids.filterNotTo(LinkedHashSet()) { marketplacePlugins.containsKey(it) }
    if (unknownIds.isNotEmpty()) {
      val available = MarketplaceRequests.loadLastCompatiblePluginModels(unknownIds, build)
        .filter(::isInstallable)
        .associateBy { it.pluginId }
      for (id in unknownIds) {
        marketplacePlugins[id] = available[id]
      }
    }
    return ids.mapNotNull(marketplacePlugins::get)
  }

  @Synchronized
  override fun findModuleOwner(moduleName: String): PluginId? {
    if (!moduleOwners.containsKey(moduleName)) {
      moduleOwners[moduleName] = MarketplaceRequests.getInstance().getCompatibleUpdateByModule(moduleName, build)
    }
    return moduleOwners[moduleName]
  }

  private fun loadCustomPlugins(repositoryUrl: String): Map<PluginId, PluginUiModel> = try {
    RepositoryHelper.loadPluginModels(repositoryUrl, build, indicator, PluginNodeModelBuilderFactory)
      .filter(::isInstallable)
      .associateBy { it.pluginId }
  }
  catch (e: IOException) {
    LOG.info("Cannot load plugins from '$repositoryUrl'", e)
    emptyMap()
  }

  private fun isInstallable(plugin: PluginUiModel): Boolean {
    val descriptor = if (plugin is PluginDto) PluginDtoDescriptorWrapper(plugin) else plugin.getDescriptor()
    return !PluginDownloader.isIncompatibleOrBrokenPlugin(descriptor, build) &&
           PluginManagementPolicy.getInstance().canInstallPlugin(descriptor)
  }
}

private val LOG = logger<RepositoryBundleInstallSources>()
