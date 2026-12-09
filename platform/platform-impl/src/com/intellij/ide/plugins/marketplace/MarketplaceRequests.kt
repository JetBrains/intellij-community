// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.marketplace

import com.intellij.diagnostic.LoadingState
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginBundleRepositoryRecord
import com.intellij.ide.plugins.PluginInfoProvider
import com.intellij.ide.plugins.PluginNode
import com.intellij.ide.plugins.auth.PluginRepositoryAuthService
import com.intellij.ide.plugins.marketplace.utils.MarketplaceUrls
import com.intellij.ide.plugins.marketplace.utils.buildOsParameter
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.newui.PluginUiModelAdapter
import com.intellij.ide.plugins.newui.PluginUiModelBuilderFactory
import com.intellij.ide.plugins.newui.Tags
import com.intellij.ide.util.PropertiesComponent
import com.intellij.internal.statistic.eventLog.fus.MachineIdManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.impl.ApplicationInfoImpl
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.updateSettings.impl.UpdateCheckerFacade
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.PluginAdvertiserService
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.PluginAdvertiserService.Companion.marketplaceIdeCodes
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.util.TimeoutCachedValue
import com.intellij.openapi.vfs.DiskQueryRelay
import com.intellij.util.PlatformUtils
import com.intellij.util.Urls
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.io.HttpRequests
import com.intellij.util.io.RequestBuilder
import com.intellij.util.io.computeDetached
import com.intellij.util.io.write
import com.intellij.util.system.CpuArch
import com.intellij.util.system.OS
import com.intellij.util.ui.IoErrorText
import com.intellij.util.withQuery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.VisibleForTesting
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import tools.jackson.core.JacksonException
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLConnection
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.seconds

private val LOG = logger<MarketplaceRequests>()

private val PLUGIN_NAMES_IN_COMMUNITY_EDITION: Map<String, String> = mapOf(
  "com.intellij.database" to "Database Tools and SQL"
)

private val objectMapper: ObjectMapper by lazy {
  JsonMapper
    .builder()
    .addModule(kotlinModule())
    .build()
}

internal fun parseMarketplaceBundleSearch(input: InputStream): List<BundleSearchResult> =
  objectMapper.readValue(input, object : TypeReference<List<BundleSearchResult>>() {})

internal data class ParsedRepositoryContent(
  val plugins: List<PluginUiModel>,
  val bundleRecords: List<PluginBundleRepositoryRecord>,
)

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@OptIn(DelicateCoroutinesApi::class)
@ApiStatus.Internal
class MarketplaceRequests(private val coroutineScope: CoroutineScope) : PluginInfoProvider {
  companion object {
    private val cacheFileUpdateLocks = ContainerUtil.createConcurrentWeakValueMap<String, Any>()
      .takeIf { System.getProperty("revert.IJPL244583") == null }
    private val cacheFilePublicationLocks = ContainerUtil.createConcurrentWeakValueMap<String, Any>()
      .takeIf { System.getProperty("revert.IJPL244583") == null }

    @JvmStatic
    fun getInstance(): MarketplaceRequests = PluginInfoProvider.getInstance() as MarketplaceRequests

    @JvmStatic
    @JvmOverloads
    fun parsePluginList(
      input: InputStream,
      pluginBuilderFactory: PluginUiModelBuilderFactory = PluginUiModelBuilderFactory.getInstance(),
    ): List<PluginUiModel> = parseRepositoryContent(input, pluginBuilderFactory).plugins

    @JvmStatic
    @JvmName("parseRepositoryContent")
    @Suppress("HttpUrlsUsage")
    internal fun parseRepositoryContent(input: InputStream, factory: PluginUiModelBuilderFactory): ParsedRepositoryContent {
      try {
        val handler = RepositoryContentHandler(factory)

        val spf = SAXParserFactory.newDefaultInstance()
        spf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        spf.setFeature("http://xml.org/sax/features/external-general-entities", false)
        spf.setFeature("http://xml.org/sax/features/external-parameter-entities", false)

        val parser = spf.newSAXParser()

        parser.parse(InputSource(input), handler)
        return ParsedRepositoryContent(handler.pluginsList, handler.bundleRecords)
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        when (e) {
          is ParserConfigurationException, is SAXException, is RuntimeException -> throw IOException(e)
          else -> throw e
        }
      }
    }

    @Deprecated("use #loadLastCompatiblePluginModels(Set<PluginId>, BuildNumber, Boolean)")
    @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
    @RequiresReadLockAbsence
    @JvmStatic
    @JvmOverloads
    fun loadLastCompatiblePluginDescriptors(
      pluginIds: Set<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
    ): List<PluginNode> {
      return loadLastCompatiblePluginModels(pluginIds, buildNumber, throwExceptions).mapNotNull { it.getDescriptor() as? PluginNode }
    }

    @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
    @RequiresReadLockAbsence
    @JvmStatic
    @JvmOverloads
    fun loadLastCompatiblePluginModels(
      pluginIds: Set<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
    ): List<PluginUiModel> {
      return try {
        getLastCompatiblePluginUpdate(pluginIds, buildNumber, throwExceptions)
          .map { loadPluginModel(it.pluginId, it, null) }
      }
      catch (pce: ProcessCanceledException) {
        throw pce
      }
      catch (e: IOException) {
        if (throwExceptions) throw e

        return emptyList()
      }
    }

    fun loadLastCompatiblePluginUpdate(
      allIds: Set<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
    ): List<IdeCompatibleUpdate> {
      return loadLastCompatiblePluginUpdate(allIds, buildNumber, throwExceptions, sendMachineId = false)
    }

    fun checkInstalledPluginUpdate(
      allIds: Set<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
    ): List<IdeCompatibleUpdate> {
      return loadLastCompatiblePluginUpdate(allIds, buildNumber, throwExceptions, sendMachineId = true)
    }

    private fun loadLastCompatiblePluginUpdate(
      allIds: Set<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
      sendMachineId: Boolean,
    ): List<IdeCompatibleUpdate> {
      LOG.info("Looking for the last compatible plugin updates for:\n$allIds\n" +
               "send machine ID: $sendMachineId")

      val chunks = mutableListOf<MutableList<PluginId>>()
      chunks.add(ArrayList(100))

      val maxLength = 3500 // 4k minus safety gap
      var currentLength = 0
      val pluginXmlIdsLength = "&pluginXmlId=".length

      for (id in allIds) {
        val adder = id.idString.length + pluginXmlIdsLength
        val newLength = currentLength + adder
        if (newLength > maxLength) {
          chunks.add(mutableListOf(id))
          currentLength = adder
        }
        else {
          currentLength = newLength
          chunks.last().add(id)
        }
      }

      return chunks.flatMap {
        loadLastCompatiblePluginsUpdate(it, buildNumber, throwExceptions, sendMachineId)
      }
    }

    @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
    @RequiresReadLockAbsence
    @JvmStatic
    @JvmOverloads
    fun getLastCompatiblePluginUpdate(
      allIds: Set<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
    ): List<IdeCompatibleUpdate> {
      return loadLastCompatiblePluginUpdate(allIds, buildNumber, throwExceptions)
    }

    private fun loadLastCompatiblePluginsUpdate(
      ids: Collection<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
      sendMachineId: Boolean = false,
    ): List<IdeCompatibleUpdate> {
      try {
        if (ids.isEmpty()) return emptyList()

        val url = URI(MarketplaceUrls.getSearchPluginsUpdatesUrl())
        val machineId = if (LoadingState.COMPONENTS_LOADED.isOccurred) {
          MachineIdManager.getAnonymizedMachineId("JetBrainsUpdates") // same as regular updates
            .takeIf { !PropertiesComponent.getInstance().getBoolean(UpdateCheckerFacade.MACHINE_ID_DISABLED_PROPERTY, false) }
        }
        else null

        val params = mutableListOf(
          "build" to ApplicationInfoImpl.orFromPluginCompatibleBuild(buildNumber),
          "os" to buildOsParameter(),
          "arch" to CpuArch.CURRENT.name
        ).apply {
          if (machineId != null && sendMachineId) {
            add("mid" to machineId)
          }
          addAll(ids.map { "pluginXmlId" to it.idString })
        }

        val query = params.joinToString(separator = "&") {
          "${it.first}=${URLEncoder.encode(it.second, StandardCharsets.UTF_8)}"
        }

        return HttpRequests.request(url.withQuery(query).toString())
          .accept(HttpRequests.JSON_CONTENT_TYPE)
          .setHeadersViaTuner()
          .productNameAsUserAgent()
          .throwStatusCodeException(throwExceptions)
          .connect {
            objectMapper.readValue(it.inputStream, object : TypeReference<List<IdeCompatibleUpdate>>() {})
          }
      }
      catch (pce: ProcessCanceledException) {
        throw pce
      }
      catch (e: Exception) {
        LOG.infoOrDebug("Can not get compatible updates from Marketplace", e)
        if (throwExceptions) {
          throw e
        }
        return emptyList()
      }
    }

    @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
    @RequiresReadLockAbsence
    @JvmStatic
    @JvmOverloads
    fun getNearestUpdate(
      ids: Set<PluginId>,
      buildNumber: BuildNumber? = null,
      throwExceptions: Boolean = false,
    ): List<NearestUpdate> {
      try {
        if (ids.isEmpty()) return emptyList()

        val data = objectMapper.writeValueAsString(CompatibleUpdateRequest(ids, buildNumber))
        return HttpRequests.post(MarketplaceUrls.getSearchNearestUpdate(), HttpRequests.JSON_CONTENT_TYPE).run {
          productNameAsUserAgent()
          throwStatusCodeException(throwExceptions)
          connect {
            it.write(data)
            val allBytes = String(it.inputStream.readAllBytes())
            objectMapper.readValue(allBytes, object : TypeReference<List<NearestUpdate>>() {})
          }
        }
      }
      catch (e: Exception) {
        LOG.infoOrDebug("Can not get compatible updates from Marketplace", e)
        if (throwExceptions) {
          throw e
        }
        return emptyList()
      }
    }

    @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
    @RequiresReadLockAbsence
    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class)
    fun loadPluginDescriptor(
      xmlId: String,
      ideCompatibleUpdate: IdeCompatibleUpdate,
      indicator: ProgressIndicator? = null,
    ): PluginNode {
      return loadPluginModel(xmlId, ideCompatibleUpdate, indicator).getDescriptor() as PluginNode
    }

    fun loadPluginModel(
      xmlId: String,
      ideCompatibleUpdate: IdeCompatibleUpdate,
      indicator: ProgressIndicator? = null,
    ): PluginUiModel {
      val updateMetadataFile = Paths.get(PathManager.getPluginTempPath(), "update-meta")
      val metadata = readOrUpdateFile(
        updateMetadataFile.resolve(ideCompatibleUpdate.externalUpdateId + ".json"),
        MarketplaceUrls.getUpdateMetaUrl(ideCompatibleUpdate.externalPluginId, ideCompatibleUpdate.externalUpdateId),
        indicator,
        IdeBundle.message("progress.downloading.plugins.meta", xmlId),
      ) {
        parseUpdateMetadata(it)
      }

      return metadata
        // Jackson 3 may deserialize marketplace metadata with external ID in `id`;
        // use requested XML ID to keep update matching stable.
        .let { if (it.xmlId == xmlId || xmlId.isEmpty()) it else it.copy(xmlId = xmlId) }
        .toUiModel()
    }

    private fun parseUpdateMetadata(input: InputStream): IntellijUpdateMetadata {
      val metadata = objectMapper.readValue(input, object : TypeReference<Map<String, Any?>>() {})

      fun text(name: String): String = metadata[name] as? String ?: ""
      fun textOrNull(name: String): String? = metadata[name] as? String
      fun textList(name: String): List<String> = (metadata[name] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
      fun textSet(name: String): Set<String> = (metadata[name] as? List<*>)?.filterIsInstance<String>()?.toCollection(LinkedHashSet())
                                               ?: emptySet()
      fun <T> typedValue(name: String, typeReference: TypeReference<T>, defaultValue: T): T {
        val value = metadata[name] ?: return defaultValue
        return runCatching { objectMapper.convertValue(value, typeReference) }.getOrDefault(defaultValue)
      }

      return IntellijUpdateMetadata(
        id = text("id"),
        xmlId = text("xmlId"),
        name = text("name"),
        description = text("description"),
        tags = textList("tags"),
        vendor = text("vendor"),
        organization = text("organization"),
        version = text("version"),
        notes = text("notes"),
        dependencies = textSet("dependencies"),
        optionalDependencies = textSet("optionalDependencies"),
        since = textOrNull("since"),
        until = textOrNull("until"),
        productCode = textOrNull("productCode"),
        url = textOrNull("url") ?: textOrNull("sourceCodeUrl"),
        size = (metadata["size"] as? Number)?.toInt() ?: 0,
        content = typedValue("content", object : TypeReference<List<PluginContentModule>>() {}, emptyList()),
        modules = typedValue("modules", object : TypeReference<List<PluginModule>>() {}, emptyList()),
        mainModuleDependencies = typedValue("mainModuleDependencies", object : TypeReference<List<ModuleDependency>>() {}, emptyList()),
        pluginAliases = textList("pluginAliases"),
      )
    }

    /**
     * @return null if failed to download brokenPlugins from the Marketplace
     */
    fun getBrokenPlugins(currentBuild: BuildNumber): Map<PluginId, Set<String>>? {
      LOG.debug { "Fetching broken plugins for build $currentBuild" }
      val brokenPlugins = try {
        readOrUpdateFile(
          Paths.get(PathManager.getPluginTempPath(), "brokenPlugins.json"),
          MarketplaceUrls.getBrokenPluginsJsonUrl(),
          null,
          ""
        ) { parseBrokenPlugins(it) }
      }
      catch (e: Exception) {
        LOG.infoOrDebug("Can not get broken plugins file from Marketplace", e)
        return null
      }
      return buildBrokenPluginsMap(brokenPlugins, currentBuild)
    }

    private fun parseBrokenPlugins(input: InputStream): List<MarketplaceBrokenPlugin> {
      val records = objectMapper.readValue(input, object : TypeReference<List<Map<String, Any?>>>() {})
      return records.map { record ->
        fun text(name: String): String = when (val value = record[name]) {
          is String -> value
          is Number -> value.toString()
          else -> ""
        }

        fun textOrNull(name: String): String? = when (val value = record[name]) {
          is String -> value
          is Number -> value.toString()
          else -> null
        }

        MarketplaceBrokenPlugin(
          id = text("id"),
          version = text("version"),
          since = textOrNull("since"),
          until = textOrNull("until"),
          originalSince = textOrNull("originalSince"),
          originalUntil = textOrNull("originalUntil"),
        )
      }
    }

    private fun buildBrokenPluginsMap(
      brokenPlugins: List<MarketplaceBrokenPlugin>,
      currentBuild: BuildNumber,
    ): HashMap<PluginId, MutableSet<String>> {
      val brokenPluginsMap = HashMap<PluginId, MutableSet<String>>()
      brokenPlugins.forEach { record ->
        try {
          val parsedOriginalUntil = record.originalUntil?.trim()
          val parsedOriginalSince = record.originalSince?.trim()
          if (!parsedOriginalUntil.isNullOrEmpty() && !parsedOriginalSince.isNullOrEmpty()) {
            val originalUntil = BuildNumber.fromString(parsedOriginalUntil, record.id, null) ?: currentBuild
            val originalSince = BuildNumber.fromString(parsedOriginalSince, record.id, null) ?: currentBuild
            val until = BuildNumber.fromString(record.until) ?: currentBuild
            val since = BuildNumber.fromString(record.since) ?: currentBuild
            if (currentBuild in originalSince..originalUntil && currentBuild !in since..until) {
              brokenPluginsMap.computeIfAbsent(PluginId.getId(record.id)) { HashSet() }.add(record.version)
            }
          }
        }
        catch (e: Exception) {
          LOG.error("cannot parse ${record}", e)
        }
      }
      return brokenPluginsMap
    }

    @JvmStatic
    @JvmName("readOrUpdateFile")
    @Throws(IOException::class)
    internal fun <T> readOrUpdateFile(
      file: Path?,
      url: String,
      indicator: ProgressIndicator?,
      @Nls indicatorMessage: String,
      parser: (InputStream) -> T,
    ): T {
      return withCacheFileUpdateLock(file) {
        val eTag = withCacheFilePublicationLock(file) {
          file
            ?.takeIf { it.exists() && Files.size(it) > 0 }
            ?.let(::loadETagForFile)
            ?.takeUnless(String::isEmpty)
        }
        LOG.debug { "Cached response $file for $url has eTag=$eTag" }
        HttpRequests.request(url)
          .tuner { connection ->
            if (eTag != null) {
              connection.setRequestProperty("If-None-Match", eTag)
            }
            if (LoadingState.COMPONENTS_REGISTERED.isOccurred) {
              serviceOrNull<PluginRepositoryAuthService>()
                ?.connectionTuner
                ?.tune(connection)
            }
          }
          .productNameAsUserAgent()
          .connect { request ->
            try {
              indicator?.checkCanceled()
              val connection = request.connection
              if (file != null && isNotModified(connection, file)) {
                LOG.debug { "Response $file from Marketplace is not modified" }
                return@connect readCacheFile(file, parser)
                               ?: throw IOException("Cannot read cached Marketplace response from '$file'")
              }

              if (indicator != null) {
                indicator.checkCanceled()
                indicator.text2 = indicatorMessage
              }
              if (file == null) {
                return@connect request.inputStream.use(parser)
              }

              LOG.debug { "Downloading new $file from Marketplace for $url" }
              val newEtag = connection.getHeaderField("ETag")
              val result = updateCacheFileUnderUpdateLock(file, { request.saveToFile(it, indicator) }, parser) {
                updateETagForFile(file, newEtag)
              }
              LOG.debug { "Downloaded new $file from Marketplace for $url, new etag=$newEtag" }
              return@connect result
            }
            catch (pce: ProcessCanceledException) {
              throw pce
            }
            catch (te: InterruptedIOException) {
              LOG.infoWithDebug("Cannot load data from ${url}, interrupted", te)
              throw te
            }
            catch (e: HttpRequests.HttpStatusException) {
              LOG.infoWithDebug("Cannot load data from ${url} (statusCode=${e.statusCode})", e)
              throw e
            }
            catch (e: Exception) {
              LOG.infoWithDebug("Error reading Marketplace file: ${e} (file=${file} URL=${url})", e)
              if (file != null && LOG.isDebugEnabled) {
                LOG.debug("File content:\n${runCatching { Files.readString(file) }.getOrElse { IoErrorText.message(e) }}")
              }
              throw e
            }
          }
      }
    }

    @VisibleForTesting
    internal fun <T> updateCacheFile(
      file: Path,
      downloader: (Path) -> Unit,
      parser: (InputStream) -> T,
    ): T = withCacheFileUpdateLock(file) {
      updateCacheFileUnderUpdateLock(file, downloader, parser)
    }

    @VisibleForTesting
    internal fun <T> readCacheFile(file: Path, parser: (InputStream) -> T): T? = withCacheFilePublicationLock(file) {
      readCacheFileUnderLock(file, parser)
    }

    private fun <T> updateCacheFileUnderUpdateLock(
      file: Path,
      downloader: (Path) -> Unit,
      parser: (InputStream) -> T,
      onPublished: () -> Unit = {},
    ): T {
      val targetFile = file.toAbsolutePath()
      val parent = targetFile.parent
      Files.createDirectories(parent)
      val temporaryFile = Files.createTempFile(parent, ".${targetFile.fileName}.", ".tmp")
      try {
        downloader(temporaryFile)
        val result = Files.newInputStream(temporaryFile).use(parser)
        withCacheFilePublicationLock(file) {
          replaceCacheFile(temporaryFile, targetFile)
          onPublished()
        }
        return result
      }
      finally {
        try {
          Files.deleteIfExists(temporaryFile)
        }
        catch (e: IOException) {
          LOG.warn("Cannot delete temporary Marketplace cache file '$temporaryFile'", e)
        }
      }
    }

    private fun <T> readCacheFileUnderLock(file: Path, parser: (InputStream) -> T): T? {
      try {
        if (!file.exists()) return null
        if (Files.size(file) == 0L) {
          invalidateCacheFile(file)
          return null
        }
        return Files.newInputStream(file).use(parser)
      }
      catch (e: Exception) {
        if (e !is IOException && e !is JacksonException) throw e

        LOG.infoOrDebug("Cannot read Marketplace cache file '$file'", e)
        invalidateCacheFile(file)
        return null
      }
    }

    private fun <T> withCacheFileUpdateLock(file: Path?, action: () -> T): T {
      return withCacheFileLock(file, cacheFileUpdateLocks, action)
    }

    private fun <T> withCacheFilePublicationLock(file: Path?, action: () -> T): T {
      return withCacheFileLock(file, cacheFilePublicationLocks, action)
    }

    private fun <T> withCacheFileLock(file: Path?, locks: ConcurrentMap<String, Any>?, action: () -> T): T {
      val lock = if (file == null || locks == null) {
        Any()
      }
      else {
        locks.getOrPut(file.absolutePathString()) { Any() }
      }
      return synchronized(lock, action)
    }

    private fun replaceCacheFile(source: Path, target: Path) {
      try {
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      }
      catch (_: AtomicMoveNotSupportedException) {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
      }
    }

    private fun invalidateCacheFile(file: Path) {
      deleteFile(file, "invalid Marketplace cache file")
      deleteFile(getETagFile(file), "Marketplace cache ETag")
    }
  }

  private val mutex: Mutex = Mutex()

  val marketplaceTagCountsSupplier: Supplier<Map<String, Int>> = TimeoutCachedValue(24, TimeUnit.HOURS) {
    getMarketplaceTagCounts()
  }

  val marketplaceTagsSupplier: Supplier<Set<String>> = Supplier { marketplaceTagCountsSupplier.get().keys }

  val marketplaceVendorsSupplier: Supplier<Set<String>> = TimeoutCachedValue(1, TimeUnit.HOURS) {
    getAllPluginsVendors()
  }

  @Throws(IOException::class)
  internal suspend fun getFeatures(param: Map<String, String>): List<FeatureImpl> {
    if (param.isEmpty()) {
      return emptyList()
    }

    try {
      return computeDetached {
        HttpRequests
          .request(MarketplaceUrls.getFeatureImplUrl(param))
          .throwStatusCodeException(false)
          .productNameAsUserAgent()
          .setHeadersViaTuner()
          .connect {
            objectMapper.readValue(
              it.inputStream,
              object : TypeReference<List<FeatureImpl>>() {}
            )
          }
      }
    }
    catch (e: Exception) {
      LOG.infoOrDebug("Can not get features from Marketplace", e)
      return emptyList()
    }
  }

  @Throws(IOException::class)
  internal suspend fun getFeatures(
    featureType: String,
    implementationName: String,
  ): List<FeatureImpl> {
    val param = mapOf(
      "featureType" to featureType,
      "implementationName" to implementationName,
      "build" to ApplicationInfoImpl.getShadowInstanceImpl().pluginCompatibleBuild,
    )
    return getFeatures(param)
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @JvmOverloads
  fun getMarketplacePlugins(indicator: ProgressIndicator? = null): Set<PluginId> {
    try {
      return readOrUpdateFile(
        Path.of(PathManager.getPluginTempPath(), MarketplaceUrls.FULL_PLUGINS_XML_IDS_FILENAME),
        MarketplaceUrls.getPluginsXmlIdsUrl(),
        indicator,
        IdeBundle.message("progress.downloading.available.plugins"),
        ::parseXmlIds,
      )
    }
    catch (e: JacksonException) {
      LOG.infoOrDebug("Cannot parse plugins from Marketplace (corrupted or truncated response)", e)
      return emptySet()
    }
    catch (e: IOException) {
      LOG.infoOrDebug("Cannot get plugins from Marketplace", e)
      return emptySet()
    }
  }

  override fun loadPlugins(indicator: ProgressIndicator?): Future<Set<PluginId>> {
    return ApplicationManager.getApplication().executeOnPooledThread(Callable {
      getMarketplacePlugins(indicator)
    })
  }

  override fun loadCachedPlugins(): Set<PluginId>? {
    try {
      val pluginXmlIdsFile = Paths.get(PathManager.getPluginTempPath(), MarketplaceUrls.FULL_PLUGINS_XML_IDS_FILENAME)
      return readCacheFile(pluginXmlIdsFile, ::parseXmlIds)
    }
    catch (e: IOException) {
      LOG.error("Cannot get plugin ids from Marketplace", e)
      return null
    }
    catch (e: JacksonException) {
      LOG.error("Cannot get plugin ids from Marketplace", e)
      return null
    }
  }

  @Deprecated("Compatibility method for external usages. Use executePluginSearch")
  @Throws(IOException::class)
  fun searchPlugins(query: String, count: Int): List<PluginNode> {
    return executePluginSearch(query, count).map { it.getDescriptor() as PluginNode }
  }

  @Throws(IOException::class)
  fun executePluginSearch(query: String, count: Int): List<PluginUiModel> {
    return executePluginSearch(query, count, false)
  }

  @Deprecated("Compatibility method for external usages. Use executePluginSearch")
  @Throws(IOException::class)
  fun searchPlugins(query: String, count: Int, includeUpgradeToCommercialIde: Boolean): List<PluginNode> {
    return executePluginSearch(query, count, includeUpgradeToCommercialIde).map { it.getDescriptor() as PluginNode }
  }

  @Throws(IOException::class)
  fun executePluginSearch(query: String, count: Int, includeUpgradeToCommercialIde: Boolean): List<PluginUiModel> {
    val activeProductCode = ApplicationInfoImpl.getShadowInstanceImpl().build.productCode
    val suggestedIdeCode = PluginAdvertiserService.getSuggestedCommercialIdeCode(activeProductCode)
    val includeIncompatible = includeUpgradeToCommercialIde && suggestedIdeCode != null

    val marketplaceSearchPluginData = HttpRequests.request(
      MarketplaceUrls.getSearchPluginsUrl(query, count, includeIncompatible)
    )
      .productNameAsUserAgent()
      .setHeadersViaTuner()
      .throwStatusCodeException(false)
      .connect {
        objectMapper.readValue(
          it.inputStream,
          object : TypeReference<List<MarketplaceSearchPluginData>>() {}
        )
      }
    // Marketplace Search Service can produce objects without "externalUpdateId". It means that an update is not in the search index yet.
    return marketplaceSearchPluginData
      .mapNotNull {
        val model = it.toPluginUiModel()

        if (it.externalUpdateId != null) return@mapNotNull model
        val nearestUpdate = it.nearestUpdate
        if (nearestUpdate == null) return@mapNotNull null
        if (nearestUpdate.compatible) return@mapNotNull model

        // filter out plugins which version is not compatible with the current IDE version,
        // but they have versions compatible with Community
        if (includeIncompatible
            && !nearestUpdate.supports(activeProductCode)
            && nearestUpdate.supports(suggestedIdeCode)) {

          model.suggestedCommercialIde = suggestedIdeCode
          model.tags = getTagsForUi(model).distinct()
          model.name = getPluginNameForUi(model)

          return@mapNotNull model
        }

        null
      }
  }

  @RequiresBackgroundThread
  @RequiresReadLockAbsence
  @Throws(IOException::class)
  internal fun searchBundles(
    search: String = "",
    offset: Int = 0,
    count: Int = 20,
  ): List<BundleSearchResult> {
    return HttpRequests.request(MarketplaceUrls.getSearchBundlesUrl(search, offset, count))
      .productNameAsUserAgent()
      .setHeadersViaTuner()
      .accept(HttpRequests.JSON_CONTENT_TYPE)
      .connect { parseMarketplaceBundleSearch(it.inputStream) }
  }

  private fun getPluginNameForUi(pluginNode: PluginUiModel): String {
    if (pluginNode.suggestedCommercialIde != null) {
      // convert name for Database plugin in Community Edition
      return PLUGIN_NAMES_IN_COMMUNITY_EDITION[pluginNode.pluginId.idString] ?: pluginNode.name!!
    }

    return pluginNode.name!!
  }

  private fun getTagsForUi(pluginUiModel: PluginUiModel): Collection<String> {
    if (pluginUiModel.suggestedCommercialIde != null) {
      // drop Paid in a Community edition if it is an Ultimate-only plugin
      val newTags = (pluginUiModel.tags ?: emptyList()).toMutableList()

      if (PlatformUtils.isIdeaCommunity()) {
        newTags -= Tags.Paid.name
        newTags += Tags.Ultimate.name
      }
      else if (PlatformUtils.isPyCharmCommunity()) {
        newTags -= Tags.Paid.name
        newTags += Tags.Pro.name
      }

      return newTags
    }

    return pluginUiModel.tags ?: mutableListOf()
  }

  private fun NearestUpdate.supports(productCode: String?): Boolean {
    if (productCode == null) return false
    val product = marketplaceIdeCodes[productCode] ?: return false

    return products.contains(product)
  }

  private fun getAllPluginsVendors(): Set<String> {
    try {
      return HttpRequests
        .request(MarketplaceUrls.getSearchAggregationUrl("organizations"))
        .setHeadersViaTuner()
        .productNameAsUserAgent()
        .throwStatusCodeException(false)
        .connect {
          objectMapper.readValue(it.inputStream, AggregationSearchResponse::class.java).aggregations.keys.toSet()
        }
    }
    catch (e: Exception) {
      LOG.infoOrDebug("Can not get organizations from Marketplace", e)
      return emptySet()
    }
  }

  private fun getMarketplaceTagCounts(): Map<String, Int> {
    try {
      return HttpRequests
        .request(MarketplaceUrls.getSearchAggregationUrl("tags"))
        .setHeadersViaTuner()
        .productNameAsUserAgent()
        .throwStatusCodeException(false)
        .connect {
          objectMapper.readValue(it.inputStream, AggregationSearchResponse::class.java).aggregations.toMap()
        }
    }
    catch (e: Exception) {
      LOG.infoOrDebug("Can not get tags from Marketplace", e)
      return emptyMap()
    }
  }

  @Deprecated("Compatibility method for external usages. Use loadPluginDetails(PluginUiModel, ProgressIndicator?)")
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence(generateAssertion = false /* IJPL-115548 */)
  @JvmOverloads
  fun loadPluginDetails(
    pluginNode: PluginNode,
    indicator: ProgressIndicator? = null,
  ): PluginNode? {
    return loadPluginDetails(PluginUiModelAdapter(pluginNode), indicator)?.getDescriptor() as? PluginNode
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence(generateAssertion = false /* IJPL-115548 */)
  @JvmOverloads
  fun loadPluginDetails(
    pluginUiModel: PluginUiModel,
    indicator: ProgressIndicator? = null,
  ): PluginUiModel? {
    val externalPluginId = pluginUiModel.externalPluginId ?: return pluginUiModel
    val externalUpdateId = pluginUiModel.externalUpdateId ?: return pluginUiModel

    try {
      return loadPluginModel(
        pluginUiModel.pluginId.idString,
        IdeCompatibleUpdate(externalUpdateId = externalUpdateId, externalPluginId = externalPluginId),
        indicator,
      ).apply {
        // these three fields are not present in `IntellijUpdateMetadata`, but present in `MarketplaceSearchPluginData`
        rating = pluginUiModel.rating
        downloads = pluginUiModel.downloads
        date = pluginUiModel.date
        suggestedCommercialIde = pluginUiModel.suggestedCommercialIde
        installSource = pluginUiModel.installSource
        tags = getTagsForUi(this).distinct()
        name = getPluginNameForUi(pluginUiModel)
      }
    }
    catch (e: IOException) {
      LOG.warn(e)
      return null
    }
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  internal fun loadPluginMetadata(pluginNode: PluginNode): IntellijPluginMetadata? {
    val externalPluginId = pluginNode.externalPluginId ?: return null
    return loadPluginMetadata(externalPluginId)
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  internal fun loadPluginMetadata(externalPluginId: String): IntellijPluginMetadata? {
    try {
      return readOrUpdateFile(
        Paths.get(PathManager.getPluginTempPath(), "plugin-meta", "${externalPluginId}.json"),
        MarketplaceUrls.getPluginMetaUrl(externalPluginId),
        null,
        ""
      ) { objectMapper.readValue(it, object : TypeReference<IntellijPluginMetadata>() {}) }
    }
    catch (e: Exception) {
      LOG.warn(e)
      return null
    }
  }

  @Deprecated("use #getLastCompatiblePluginUpdateModel(PluginId, BuildNumber, ProgressIndicator)")
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  @JvmOverloads
  fun getLastCompatiblePluginUpdate(
    pluginId: PluginId,
    buildNumber: BuildNumber? = null,
    indicator: ProgressIndicator? = null,
  ): PluginNode? {
    return getLastCompatiblePluginUpdateModel(pluginId, buildNumber, indicator)?.getDescriptor() as? PluginNode
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  @JvmOverloads
  fun getLastCompatiblePluginUpdateModel(
    pluginId: PluginId,
    buildNumber: BuildNumber? = null,
    indicator: ProgressIndicator? = null,
  ): PluginUiModel? {
    return getLastCompatiblePluginUpdate(setOf(pluginId), buildNumber, false).firstOrNull()
      ?.let { loadPluginModel(pluginId.idString, it, indicator) }
  }

  fun getCompatibleUpdateByModule(module: String): PluginId? = getCompatibleUpdateByModule(module, null)

  internal fun getCompatibleUpdateByModule(module: String, build: BuildNumber?): PluginId? {
    try {
      val params = mapOf(
        "build" to ApplicationInfoImpl.orFromPluginCompatibleBuild(build),
        "module" to module,
        "os" to buildOsParameter(),
        "arch" to CpuArch.CURRENT.name
      )

      val url = Urls.newFromEncoded(MarketplaceUrls.getSearchPluginsUpdatesUrl())
        .addParameters(params)
        .toExternalForm()

      return HttpRequests.request(url)
        .accept(HttpRequests.JSON_CONTENT_TYPE)
        .setHeadersViaTuner()
        .productNameAsUserAgent()
        .throwStatusCodeException(false)
        .connect {
          objectMapper.readValue(it.inputStream, object : TypeReference<List<IdeCompatibleUpdate>>() {})
        }.firstOrNull()
        ?.pluginId
        ?.let { PluginId.getId(it) }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.infoOrDebug("Can not get compatible update by module from Marketplace", e)
      return null
    }
  }

  private val jetbrainsPluginsIds: AtomicReference<Set<PluginId>?> = AtomicReference(null)

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  private fun loadJetBrainsMarketplacePlugins(indicator: ProgressIndicator? = null) {
    if (jetbrainsPluginsIds.get() != null) return

    try {
      val ids = readOrUpdateFile(
        getPluginXmlIdsPath(),
        MarketplaceUrls.getJBPluginsXmlIdsUrl(),
        indicator,
        IdeBundle.message("progress.downloading.available.plugins"),
        ::parseXmlIds,
      )
      jetbrainsPluginsIds.set(ids) // fresh update, always set
    }
    catch (e: Throwable) {
      LOG.infoOrDebug("Cannot get the list of JetBrains plugins from Marketplace", e)
    }
  }

  private fun schedulePluginIdsUpdate() {
    coroutineScope.launch {
      delay(30.seconds)

      mutex.withLock {
        loadJetBrainsMarketplacePlugins()
        loadExtensionsForIdes()
      }
    }
  }

  fun loadCachedJBPlugins(): Set<PluginId>? {
    jetbrainsPluginsIds.get()?.let { return it }

    val pluginIds = try {
      DiskQueryRelay.compute<Set<PluginId>?, IOException> {
        readCacheFile(getPluginXmlIdsPath(), ::parseXmlIds)
      }
    }
    catch (t: IOException) {
      LOG.debug("Cannot read Marketplace XML ids file", t)
      null
    }

    if (pluginIds != null) {
      jetbrainsPluginsIds.compareAndSet(null, pluginIds)
      return pluginIds
    }

    // can't find/read jb plugins XML ids cache file, schedule reload
    schedulePluginIdsUpdate()
    return null
  }

  private fun getPluginXmlIdsPath(): Path {
    return PathManager.getSystemDir()
      .resolve("plugins")
      .resolve(MarketplaceUrls.JB_PLUGINS_XML_IDS_FILENAME)
  }

  @Volatile
  private var extensionsFromServer: Map<String, List<String>>? = null

  @Volatile
  private var extensionsFromBackup: Map<String, List<String>>? = null

  val extensionsForIdes: Map<String, List<String>>?
    get() {
      if (extensionsFromServer != null) return extensionsFromServer
      if (extensionsFromBackup != null) return extensionsFromBackup

      try {
        val extensionsBackupFile = getExtensionsBackupPath()
        if (Files.exists(extensionsBackupFile)) {
          extensionsFromBackup = objectMapper.readValue(extensionsBackupFile,
                                                        object : TypeReference<Map<String, List<String>>>() {})
        }
      }
      catch (e: Exception) {
        LOG.infoOrDebug("Cannot read extensions from local cache file", e)
        extensionsFromBackup = emptyMap()
      }

      schedulePluginIdsUpdate()
      return extensionsFromBackup
    }

  private fun loadExtensionsForIdes() {
    if (extensionsFromServer != null) return

    try {
      HttpRequests.request(MarketplaceUrls.getIdeExtensionsJsonUrl())
        .productNameAsUserAgent()
        .setHeadersViaTuner()
        .throwStatusCodeException(false)
        .connect {
          val newExtensions = deserializeExtensionsForIdes(it.inputStream)

          if (newExtensions != null) {
            val extensionsBackupFile = getExtensionsBackupPath()
            try {
              objectMapper.writeValue(extensionsBackupFile, newExtensions)
            }
            catch (e: Exception) {
              LOG.infoOrDebug("Cannot save supported extensions from Marketplace", e)
            }
          }
        }
    }
    catch (e: Exception) {
      LOG.infoOrDebug("Cannot get supported extensions from Marketplace", e)
      extensionsFromServer = emptyMap()
    }
  }

  private fun getExtensionsBackupPath(): Path {
    return PathManager.getTempDir().resolve(MarketplaceUrls.EXTENSIONS_BACKUP_FILENAME)
  }

  @VisibleForTesting
  fun deserializeExtensionsForIdes(stream: InputStream): Map<String, List<String>>? {
    extensionsFromServer = objectMapper.readValue(stream, object : TypeReference<Map<String, List<String>>>() {})
    return extensionsFromServer
  }

  private fun parseXmlIds(input: InputStream): Set<PluginId> {
    return objectMapper.readValue(input, object : TypeReference<Set<String>>() {})
      .mapTo(HashSet()) { PluginId.getId(it) }
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  fun loadPluginReviews(pluginId: PluginId, page: Int): List<PluginReviewComment>? {
    try {
      return HttpRequests.request(MarketplaceUrls.getPluginReviewsUrl(pluginId, page))
        .setHeadersViaTuner()
        .productNameAsUserAgent()
        .throwStatusCodeException(false)
        .connect {
          objectMapper.readValue(it.inputStream, object : TypeReference<List<PluginReviewComment>>() {})
        }
    }
    catch (e: IOException) {
      LOG.warn(e)
      return null
    }
  }
}

/**
 * NB! this call will overwrite any previous tuners set by {@link RequestBuilder#tuner}
 */
fun RequestBuilder.setHeadersViaTuner(): RequestBuilder {
  return if (LoadingState.COMPONENTS_REGISTERED.isOccurred) {
    serviceOrNull<PluginRepositoryAuthService>()
      ?.connectionTuner
      ?.let(::tuner) ?: this
  }
  else {
    this
  }
}

private const val NO_ETAG = ""

private fun loadETagForFile(file: Path): String {
  val eTagFile = getETagFile(file)
  try {
    if (!eTagFile.exists()) return NO_ETAG

    val lines = Files.readAllLines(eTagFile)
    if (lines.size == 1) {
      return lines[0]
    }

    LOG.warn("Can't load ETag from '" + eTagFile + "'. Unexpected number of lines: " + lines.size)
    Files.deleteIfExists(eTagFile)
  }
  catch (_: NoSuchFileException) {
  }
  catch (e: IOException) {
    LOG.warn("Can't load ETag from '$eTagFile'", e)
  }
  return NO_ETAG
}

private fun getETagFile(file: Path): Path = file.parent.resolve("${file.fileName}.etag")

private fun saveETagForFile(file: Path, eTag: String) {
  val eTagFile = getETagFile(file)
  try {
    eTagFile.write(eTag)
  }
  catch (e: IOException) {
    LOG.warn("Can't save ETag to '$eTagFile'", e)
  }
}

private fun updateETagForFile(file: Path, eTag: String?) {
  if (eTag != null) {
    saveETagForFile(file, eTag)
  }
  else {
    deleteFile(getETagFile(file), "obsolete Marketplace cache ETag")
  }
}

private fun deleteFile(file: Path, description: String) {
  try {
    Files.deleteIfExists(file)
  }
  catch (e: IOException) {
    LOG.warn("Cannot delete $description '$file'", e)
  }
}

private fun isNotModified(urlConnection: URLConnection, file: Path?): Boolean {
  return file != null && file.exists() && Files.size(file) > 0 &&
         urlConnection is HttpURLConnection && urlConnection.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED
}

private data class CompatibleUpdateRequest(
  val build: String,
  val pluginXMLIds: List<String>,
  val os: String = OS.CURRENT.name,
  val arch: String = CpuArch.CURRENT.name,
) {

  @JvmOverloads
  constructor(
    pluginIds: Set<PluginId>,
    buildNumber: BuildNumber? = null,
  ) : this(
    ApplicationInfoImpl.orFromPluginCompatibleBuild(buildNumber),
    pluginIds.map { it.idString },
  )
}

private fun Logger.infoOrDebug(
  message: String,
  throwable: Throwable,
) {
  if (isDebugEnabled) {
    debug(message, throwable)
  }
  else {
    info("$message: ${throwable.message}")
  }
}
