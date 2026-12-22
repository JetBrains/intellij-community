// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.plugins.marketplace.BundleSearchResult
import com.intellij.ide.plugins.marketplace.MarketplaceRequests
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.util.BuildNumber
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import com.intellij.util.text.VersionComparatorUtil
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xml.sax.Attributes
import org.xml.sax.helpers.AttributesImpl
import java.io.IOException
import java.net.URI

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal object PluginBundleRepository {
  @JvmStatic
  fun processRecords(
    records: List<PluginBundleRepositoryRecord>,
    repositoryUrl: String,
    build: BuildNumber,
  ): PluginBundleRepositoryResult {
    if (records.isEmpty()) return PluginBundleRepositoryResult(emptyList(), emptyList())

    val bundles = LinkedHashMap<PluginBundleId, PluginBundleRepositoryEntry>()
    val errors = ArrayList<String>()
    records.forEachIndexed { index, record ->
      val entry = try {
        record.toEntry(repositoryUrl)
      }
      catch (e: IllegalArgumentException) {
        errors.add("Bundle record ${index + 1}: ${e.message}")
        return@forEachIndexed
      }
      if (entry.buildRange?.let { build !in it } == true) return@forEachIndexed

      val previous = bundles[entry.id]
      if (previous == null || VersionComparatorUtil.compare(entry.version, previous.version) > 0) {
        bundles[entry.id] = entry
      }
    }
    return PluginBundleRepositoryResult(bundles.values.toList(), errors)
  }

  fun fromMarketplace(node: BundleSearchResult): PluginBundleRepositoryEntry {
    val descriptorUri = URI.create(node.downloadUrl)
    require(descriptorUri.scheme.equals("https", ignoreCase = true) && descriptorUri.host != null && descriptorUri.rawUserInfo == null) {
      "Bundle downloadUrl must be an HTTPS URL"
    }
    require(node.name.isNotBlank()) { "Bundle name must contain text" }
    require(node.version.isNotBlank()) { "Bundle version must contain text" }

    val pluginIds = HashSet<PluginId>()
    return PluginBundleRepositoryEntry(
      id = PluginBundleId(node.bundleId),
      name = node.name,
      vendor = null,
      version = node.version,
      buildRange = null,
      included = node.corePlugins.mapIndexed { index, plugin -> readBundlePluginId(plugin.xmlId, "corePlugins", index, pluginIds) },
      recommended = node.recommendedPlugins.mapIndexed { index, plugin -> readBundlePluginId(plugin.xmlId, "recommendedPlugins", index, pluginIds) },
      replaces = node.replaces,
      repositoryUrl = null,
      descriptorUri = descriptorUri,
    )
  }

  /**
   * Loads the bundles of the Marketplace, one page of [pageSize] records at a time. The Marketplace sends the build of
   * the IDE, so it answers only the compatible bundles. An invalid record is logged, and the other records stay.
   *
   * It blocks, so call it on a background dispatcher.
   */
  @Throws(IOException::class)
  suspend fun loadMarketplaceBundles(pageSize: Int = MARKETPLACE_PAGE_SIZE): List<PluginBundleRepositoryEntry> = buildList {
    val marketplace = MarketplaceRequests.getInstance()
    var offset = 0
    do {
      currentCoroutineContext().ensureActive()
      val page = marketplace.searchBundles(offset = offset, count = pageSize)
      for (node in page) {
        try {
          add(fromMarketplace(node))
        }
        catch (e: IllegalArgumentException) {
          LOG.info("Ignoring invalid Marketplace bundle '${node.bundleId}'", e)
        }
      }
      offset += page.size
    }
    while (page.size == pageSize)
  }

  @RequiresBackgroundThread
  @RequiresReadLockAbsence
  @Throws(IOException::class)
  fun loadDescriptorFile(entry: PluginBundleRepositoryEntry, indicator: ProgressIndicator? = null): PluginBundleDescriptorFile =
    MarketplaceRequests.readOrUpdateFile(null, entry.descriptorUri.toString(), indicator, "") { input ->
      val descriptorFile = try {
        PluginBundleDescriptorFile.read(input)
      }
      catch (e: IllegalArgumentException) {
        throw IOException("Invalid descriptor for bundle '${entry.id.value}'", e)
      }
      val descriptor = descriptorFile.descriptor
      val mismatch = when {
        descriptor.id != entry.id -> "id"
        descriptor.version != entry.version -> "version"
        entry.buildRange != null && descriptor.buildRange != entry.buildRange -> "build range"
        descriptor.included != entry.included -> "included"
        descriptor.recommended != entry.recommended -> "recommended"
        else -> null
      }
      if (mismatch != null) throw IOException("Bundle descriptor field '$mismatch' differs from the repository record")
      descriptorFile
    }
}

/** The number of Marketplace bundle records of one page. */
private const val MARKETPLACE_PAGE_SIZE = 20

private val LOG = logger<PluginBundleRepository>()

internal data class PluginBundleRepositoryResult(val bundles: List<PluginBundleRepositoryEntry>, val errors: List<String>)

internal data class PluginBundleRepositoryEntry(
  val id: PluginBundleId,
  val name: String,
  val vendor: String?,
  val version: String,
  val buildRange: PluginBundleBuildRange?,
  val included: List<PluginId>,
  val recommended: List<PluginId>,
  val replaces: String?,
  val repositoryUrl: String?,
  val descriptorUri: URI,
) {
  val isMarketplace: Boolean get() = repositoryUrl == null
}

internal class PluginBundleRepositoryRecord(attributes: Attributes) {
  private val attributes = AttributesImpl(attributes)
  private val included = ArrayList<String?>()
  private val recommended = ArrayList<String?>()

  fun addPlugin(tag: String, id: String?) {
    when (tag) {
      "included-plugin" -> included.add(id)
      "recommended-plugin" -> recommended.add(id)
    }
  }

  fun toEntry(repositoryUrl: String): PluginBundleRepositoryEntry {
    val id = PluginBundleId(requireAttribute("id"))
    val pluginIds = HashSet<PluginId>()
    return PluginBundleRepositoryEntry(
      id = id,
      name = requireAttribute("name"),
      vendor = requireAttribute("vendor"),
      version = requireAttribute("version"),
      buildRange = PluginBundleBuildRange.parse(attributes.getValue("since-build"), attributes.getValue("until-build")),
      included = included.mapIndexed { index, value -> readBundlePluginId(value, "included-plugin", index, pluginIds) },
      recommended = recommended.mapIndexed { index, value -> readBundlePluginId(value, "recommended-plugin", index, pluginIds) },
      replaces = attributes.getValue("replaces"),
      repositoryUrl = repositoryUrl,
      descriptorUri = resolveDescriptorUri(repositoryUrl),
    )
  }

  private fun requireAttribute(name: String): String {
    val value = attributes.getValue(name)
    require(!value.isNullOrBlank()) { "Bundle attribute '$name' must contain text" }
    return value
  }

  private fun resolveDescriptorUri(repositoryUrl: String): URI {
    val link = requireAttribute("download-url")
    val uri = try {
      if (link.startsWith('?')) URI.create(repositoryUrl.substringBefore('#').substringBefore('?') + link)
      else URI.create(repositoryUrl).resolve(link)
    }
    catch (_: IllegalArgumentException) {
      throw IllegalArgumentException("Bundle attribute 'download-url' must be a valid URL")
    }
    val supported = when (uri.scheme?.lowercase()) {
      "http", "https" -> !uri.rawAuthority.isNullOrEmpty()
      "file" -> uri.rawPath?.startsWith('/') == true
      else -> false
    }
    require(supported) { "Bundle attribute 'download-url' must resolve to an HTTP, HTTPS, or file URL" }
    return uri
  }
}
