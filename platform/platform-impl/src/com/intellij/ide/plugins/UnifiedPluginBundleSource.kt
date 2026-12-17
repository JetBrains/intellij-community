// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.plugins.newui.CustomPluginRepository
import com.intellij.ide.plugins.newui.CustomPluginRepositoryLoadResult
import com.intellij.ide.plugins.newui.PluginSource
import com.intellij.ide.plugins.newui.PluginUiModelBuilderFactory
import com.intellij.ide.plugins.unified.PluginItemState
import com.intellij.ide.plugins.unified.UnifiedPluginRepositoryContent
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.ui.MixedColorProducer
import com.intellij.ui.svg.loadSvg
import com.intellij.util.DataUrl
import com.intellij.util.ImageLoader
import com.intellij.util.ui.ImageUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.IOException

internal fun loadLocalRepositoryContent(repository: CustomPluginRepository): UnifiedPluginRepositoryContent {
  val content = RepositoryHelper.loadCustomRepository(repository.id, null, null, PluginUiModelBuilderFactory.getInstance())
  val plugins = content.plugins().onEach { it.source = PluginSource.LOCAL }
  return UnifiedPluginRepositoryContent(CustomPluginRepositoryLoadResult(plugins), content.bundles())
}

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class UnifiedPluginBundleSource(
  private val scope: CoroutineScope,
  private val registry: PluginBundleRegistry,
  private val catalog: Flow<List<PluginBundleRepositoryEntry>>,
  private val loadMarketplaceBundles: suspend () -> List<PluginBundleRepositoryEntry>,
  private val loadMarketplaceMembers: suspend (Set<PluginId>) -> List<PluginItemState>,
) {
  private val descriptorDispatcher = Dispatchers.IO.limitedParallelism(4)
  private val mutableState = MutableStateFlow<List<UnifiedPluginBundleItem>>(emptyList())
  private val installedRevision = MutableStateFlow(0L)
  private val marketplaceRefreshRevision = MutableStateFlow(0L)
  private val requestedMemberIds = MutableStateFlow<Set<PluginId>>(emptySet())
  private val mutableMarketplaceMembers = MutableStateFlow<Map<PluginId, PluginItemState>>(emptyMap())
  val state = mutableState.asStateFlow()
  val marketplaceMembers = mutableMarketplaceMembers.asStateFlow()

  fun start() {
    val marketplaceCatalog = MutableStateFlow<MarketplaceCatalog?>(null)
    scope.launch {
      marketplaceRefreshRevision.collectLatest { revision ->
        val entries = try {
          loadMarketplaceBundles()
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.info("Cannot load plugin bundles from Marketplace", e)
          marketplaceCatalog.value?.entries.orEmpty()
        }
        currentCoroutineContext().ensureActive()
        marketplaceCatalog.value = MarketplaceCatalog(revision, entries)
      }
    }
    scope.launch {
      val checked = HashSet<PluginId>()
      requestedMemberIds.collectLatest { ids ->
        val missing = ids - checked
        if (missing.isEmpty()) return@collectLatest
        val found = try {
          loadMarketplaceMembers(missing)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.info("Cannot load plugin bundle members from Marketplace", e)
          return@collectLatest
        }
        ensureActive()
        checked.addAll(missing)
        mutableMarketplaceMembers.update { it + found.associateBy(PluginItemState::pluginId) }
      }
    }
    scope.launch {
      val requests = HashMap<PluginBundleRepositoryEntry, Job>()
      val descriptorResults = MutableStateFlow<Map<PluginBundleRepositoryEntry, UnifiedPluginBundleItem?>>(emptyMap())
      var installedCatalogRevision = -1L
      var marketplaceCatalogRevision = 0L
      var initialMarketplaceLoadFinished = false
      var installed = emptyList<UnifiedPluginBundleItem>()
      combine(
        catalog.distinctUntilChanged(), marketplaceCatalog, installedRevision, descriptorResults,
      ) { custom, marketplace, installedRevision, results ->
        if (installedCatalogRevision != installedRevision) {
          installed = readInstalled()
          installedCatalogRevision = installedRevision
        }
        val retryMarketplace = marketplace != null && marketplace.revision != marketplaceCatalogRevision
        if (marketplace != null) marketplaceCatalogRevision = marketplace.revision
        val installedIds = installed.mapTo(HashSet(), UnifiedPluginBundleItem::id)
        val marketplaceEntries = marketplace?.entries.orEmpty().filterNot { it.id in installedIds }.distinctBy { it.id }
        val customEntries = if (marketplace == null) emptyList() else custom.filterNot { it.id in installedIds }.distinctBy { it.id }
        val entries = marketplaceEntries + customEntries
        val entrySet = entries.toHashSet()
        val discarded = requests.keys.filterTo(HashSet()) { entry ->
          entry !in entrySet || (retryMarketplace && entry.isMarketplace && results[entry] == null)
        }
        discarded.forEach { requests.remove(it)?.cancel() }
        if (results.keys.any { it !in entrySet || it in discarded }) {
          descriptorResults.update { it.filterKeys { entry -> entry in entrySet && entry !in discarded } }
        }
        for (entry in entries) {
          requests.getOrPut(entry) {
            launch(descriptorDispatcher) {
              val item = readCatalogEntry(entry)
              descriptorResults.update { current ->
                ensureActive()
                current + (entry to item)
              }
            }
          }
        }
        if (!initialMarketplaceLoadFinished && marketplace != null) {
          initialMarketplaceLoadFinished = marketplaceEntries.all { it in results && it !in discarded }
        }
        val marketplaceItems = marketplaceEntries.mapNotNull(results::get)
        val customItems = if (initialMarketplaceLoadFinished) {
          customEntries.map { results[it] ?: UnifiedPluginBundleItem(repositoryEntry = it) }
        }
        else emptyList()
        installed + (marketplaceItems + customItems).distinctBy(UnifiedPluginBundleItem::id)
      }.collect { mutableState.value = it }
    }
  }

  fun refreshInstalled() {
    installedRevision.update { it + 1 }
  }

  fun refreshMarketplace() {
    marketplaceRefreshRevision.update { it + 1 }
  }

  fun requestMarketplaceMembers(ids: Set<PluginId>) {
    requestedMemberIds.value = ids
  }

  private fun readInstalled(): List<UnifiedPluginBundleItem> = try {
    val sources = service<PluginBundleUpdateSources>()
    registry.list().map { descriptor ->
      UnifiedPluginBundleItem(descriptor = descriptor, artwork = loadBundleArtwork(descriptor.icon),
                              installedSource = sources[descriptor.id])
    }
  }
  catch (e: IOException) {
    LOG.warn("Cannot read installed plugin bundles", e)
    emptyList()
  }

  private suspend fun readCatalogEntry(entry: PluginBundleRepositoryEntry): UnifiedPluginBundleItem? {
    return try {
      val descriptor = coroutineToIndicator { PluginBundleRepository.loadDescriptorFile(entry, it).descriptor }
      require(!entry.isMarketplace || descriptor.isCompatibleWith(PluginManagerCore.buildNumber)) {
        "Bundle '${entry.id.value}' does not support this build"
      }
      UnifiedPluginBundleItem(entry, descriptor, loadBundleArtwork(descriptor.icon))
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      if (entry.isMarketplace) {
        LOG.warn("Cannot load Marketplace bundle '${entry.id.value}'", e)
        return null
      }
      LOG.info("Cannot load plugin bundle '${entry.id.value}' from '${entry.repositoryUrl}'", e)
      UnifiedPluginBundleItem(repositoryEntry = entry, descriptorFailed = true)
    }
  }

  private data class MarketplaceCatalog(val revision: Long, val entries: List<PluginBundleRepositoryEntry>)
}

internal data class UnifiedPluginBundleItem(
  val repositoryEntry: PluginBundleRepositoryEntry? = null,
  val descriptor: PluginBundleDescriptor? = null,
  val artwork: BundleArtwork? = null,
  val descriptorFailed: Boolean = false,
  private val installedSource: PluginBundleUpdateSources.Entry? = null,
) {
  val id: PluginBundleId = descriptor?.id ?: requireNotNull(repositoryEntry).id
  val name: String = descriptor?.name ?: requireNotNull(repositoryEntry).name
  val vendor: String? = descriptor?.vendor ?: repositoryEntry?.vendor
  val repositoryUrl: String? get() = repositoryEntry?.repositoryUrl ?: installedSource?.repositoryUrl
  val isMarketplace: Boolean get() = repositoryEntry?.isMarketplace ?: (installedSource != null && installedSource.repositoryUrl == null)
  val included = descriptor?.included ?: requireNotNull(repositoryEntry).included
  val recommended = descriptor?.recommended ?: requireNotNull(repositoryEntry).recommended
  val replaces = descriptor?.replaces ?: repositoryEntry?.replaces
  val installed: Boolean get() = repositoryEntry == null
}

internal data class BundleArtwork(val icon: BufferedImage, val gradient: BufferedImage?)

private fun loadBundleArtwork(dataUrl: String?): BundleArtwork? {
  if (dataUrl == null) return null
  return try {
    val data = DataUrl.parse(dataUrl)
    val image = if (data.contentType.equals("image/svg+xml", ignoreCase = true)) loadSvg(data.data, 1f)
    else ImageLoader.loadFromBytes(data.data)?.let { ImageUtil.toBufferedImage(it) } ?: return null
    BundleArtwork(image, createBundleGradient(image))
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    LOG.debug("Cannot load a plugin bundle icon", e)
    null
  }
}

private fun createBundleGradient(icon: BufferedImage): BufferedImage? {
  val middleX = (icon.width + 1) / 2
  val middleY = (icon.height + 1) / 2
  val left = 0 until middleX
  val right = middleX until icon.width
  val top = 0 until middleY
  val bottom = middleY until icon.height
  val colors = listOf(
    sampleBundleColor(icon, left, top), sampleBundleColor(icon, right, top),
    sampleBundleColor(icon, left, bottom), sampleBundleColor(icon, right, bottom),
  )
  val fallback = colors.firstNotNullOfOrNull { it } ?: return null
  val (topLeft, topRight, bottomLeft, bottomRight) = colors.map { it ?: fallback }
  val topEdge = MixedColorProducer(topLeft, topRight)
  val bottomEdge = MixedColorProducer(bottomLeft, bottomRight)
  val image = BufferedImage(64, 16, BufferedImage.TYPE_INT_ARGB)
  val pixels = IntArray(image.width * image.height)
  for (x in 0 until image.width) {
    val horizontal = x.toDouble() / (image.width - 1)
    val column = MixedColorProducer(topEdge.produce(horizontal), bottomEdge.produce(horizontal))
    for (y in 0 until image.height) {
      val vertical = y.toDouble() / (image.height - 1)
      pixels[y * image.width + x] = column.produce(vertical).rgb
    }
  }
  image.setRGB(0, 0, image.width, image.height, pixels, 0, image.width)
  return image
}

private fun sampleBundleColor(icon: BufferedImage, xRange: IntRange, yRange: IntRange): Color? {
  var redSum = 0
  var greenSum = 0
  var blueSum = 0
  var chromaSum = 0
  for (y in yRange step (icon.height / 24).coerceAtLeast(1)) {
    for (x in xRange step (icon.width / 24).coerceAtLeast(1)) {
      val pixel = icon.getRGB(x, y)
      if ((pixel ushr 24) < 160) continue
      val red = (pixel ushr 16) and 255
      val green = (pixel ushr 8) and 255
      val blue = pixel and 255
      val chroma = maxOf(red, green, blue) - minOf(red, green, blue)
      redSum += red * chroma
      greenSum += green * chroma
      blueSum += blue * chroma
      chromaSum += chroma
    }
  }
  if (chromaSum == 0) return null
  return Color(redSum / chromaSum, greenSum / chromaSum, blueSum / chromaSum)
}

private val LOG = logger<UnifiedPluginBundleSource>()
