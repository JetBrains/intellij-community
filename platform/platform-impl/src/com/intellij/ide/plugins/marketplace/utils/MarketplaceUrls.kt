// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.marketplace.utils

import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.openapi.application.impl.ApplicationInfoImpl
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.BuildNumber
import com.intellij.util.Url
import com.intellij.util.Urls
import com.intellij.util.io.URLUtil
import com.intellij.util.system.CpuArch
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.jetbrains.annotations.ApiStatus
import java.net.URI

@ApiStatus.Internal
object MarketplaceUrls {
  private val IDE_BUILD_FOR_REQUEST = URLUtil.encodeURIComponent(ApplicationInfoImpl.getShadowInstanceImpl().pluginCompatibleBuild)

  const val FULL_PLUGINS_XML_IDS_FILENAME: String = "pluginsXMLIds.json"
  const val JB_PLUGINS_XML_IDS_FILENAME: String = "jbPluginsXMLIds.json"
  const val EXTENSIONS_BACKUP_FILENAME: String = "pluginsFeatures.json"

  @JvmStatic
  fun getPluginManagerUrl(): String = MarketplaceCustomizationService.getInstance().getPluginManagerUrl().trimEnd('/')

  @JvmStatic
  fun getPluginManagerHost(): String = URI(getPluginManagerUrl()).host!!

  private fun getDownloadUrl() = MarketplaceCustomizationService.getInstance().getPluginDownloadUrl().trimEnd('/')

  fun getPluginMetaUrl(externalPluginId: String): String = "${getPluginManagerUrl()}/files/$externalPluginId/meta.json"
  fun getUpdateMetaUrl(externalPluginId: String, externalUpdateId: String): String =
    "${getPluginManagerUrl()}/files/$externalPluginId/$externalUpdateId/meta.json"

  fun getJBPluginsXmlIdsUrl(): String = "${getPluginManagerUrl()}/files/$JB_PLUGINS_XML_IDS_FILENAME"

  fun getPluginsXmlIdsUrl(): String = "${getPluginManagerUrl()}/files/$FULL_PLUGINS_XML_IDS_FILENAME"

  fun getBrokenPluginsJsonUrl(): String = "${getPluginManagerUrl()}/files/brokenPlugins.json"

  fun getIdeExtensionsJsonUrl(): Url = Urls.newFromEncoded(
    "${getPluginManagerUrl()}/files/IDE/extensions.json"
  ).addParameters(mapOf("build" to IDE_BUILD_FOR_REQUEST))

  fun getFeatureImplUrl(param: Map<String, String>): Url = Urls.newFromEncoded(
    "${getPluginManagerUrl()}/feature/getImplementations"
  ).addParameters(param)

  fun getSearchAggregationUrl(field: String): Url = Urls.newFromEncoded(
    "${getPluginManagerUrl()}/api/search/aggregation/$field"
  ).addParameters(mapOf("build" to IDE_BUILD_FOR_REQUEST))

  fun getSearchPluginsUpdatesUrl(): String = Urls.newFromEncoded("${getPluginManagerUrl()}/api/search/updates/compatible").toExternalForm()

  fun getSearchNearestUpdate(): String = Urls.newFromEncoded("${getPluginManagerUrl()}/api/search/updates/nearest").toExternalForm()

  @OptIn(LowLevelLocalMachineAccess::class)
  fun getSearchPluginsUrl(query: String, count: Int, includeIncompatible: Boolean): Url {
    val params = mapOf(
      "build" to IDE_BUILD_FOR_REQUEST,
      "max" to count.toString(),
      "all" to includeIncompatible.toString(),
      "os" to buildOsParameter(),
      "arch" to CpuArch.CURRENT.name
    )
    return Urls.newFromEncoded(
      "${getPluginManagerUrl()}/api/search/plugins?$query"
    ).addParameters(params)
  }

  @OptIn(LowLevelLocalMachineAccess::class)
  internal fun getSearchBundlesUrl(search: String, offset: Int, count: Int): Url {
    val host = System.getProperty("idea.marketplace.bundles.host")?.trimEnd('/') ?: getPluginManagerUrl()
    val parameters = mutableMapOf(
      "build" to ApplicationInfoImpl.getShadowInstanceImpl().pluginCompatibleBuild,
      "os" to buildOsParameter(),
      "arch" to CpuArch.CURRENT.name,
      "offset" to offset.toString(),
      "max" to count.toString(),
    )
    if (search.isNotEmpty()) {
      parameters["search"] = search
    }
    return Urls.newFromEncoded("$host/api/search/bundles").addParameters(parameters)
  }

  fun getPluginReviewsUrl(pluginId: PluginId, page: Int): Url {
    val pageValue = if (page == 1) "" else "?page=$page"
    return Urls.newFromEncoded("${getPluginManagerUrl()}/api/products/intellij/plugins/${pluginId.urlEncode()}/comments$pageValue")
  }

  @JvmStatic
  fun getPluginHomepage(pluginId: PluginId): String? = MarketplaceCustomizationService.getInstance().getPluginHomepageUrl(pluginId)

  @JvmStatic
  fun getPluginReviewNoteUrl(): String = "${getPluginManagerUrl()}/docs/marketplace/reviews-policy.html" // plugin manager url?

  @JvmStatic
  fun getPluginWriteReviewUrl(pluginId: PluginId, version: String? = null): String = buildString {
    append("${getPluginManagerUrl()}/intellij/${pluginId.urlEncode()}/review/new")
    append("?build=$IDE_BUILD_FOR_REQUEST")
    version?.let {
      append("&version=$it")
    }
  }

  @JvmStatic
  @OptIn(LowLevelLocalMachineAccess::class)
  fun getPluginDownloadUrl(
    descriptor: PluginUiModel,
    uuid: String,
    buildNumber: BuildNumber?,
    currentVersion: IdeaPluginDescriptor?,
  ): String {
    val updatedFrom = currentVersion?.version ?: ""
    val parameters = hashMapOf(
      "id" to descriptor.pluginId.idString,
      "build" to ApplicationInfoImpl.orFromPluginCompatibleBuild(buildNumber),
      "uuid" to uuid,
      "updatedFrom" to updatedFrom,
      "os" to buildOsParameter(),
      "arch" to CpuArch.CURRENT.name
    )
   descriptor.channel?.let {
      parameters["channel"] = it
    }

    return Urls.newFromEncoded(getDownloadUrl())
      .addParameters(parameters)
      .toExternalForm()
  }

  private fun PluginId.urlEncode(): String = URLUtil.encodeURIComponent(idString)
}

@OptIn(LowLevelLocalMachineAccess::class)
internal fun buildOsParameter(): String = "${OS.CURRENT} ${OS.CURRENT.version()}"
