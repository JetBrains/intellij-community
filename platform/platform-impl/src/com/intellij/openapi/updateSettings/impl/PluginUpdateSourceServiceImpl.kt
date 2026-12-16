// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.configurationStore.ForeignStateReader
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.RepositoryHelper
import com.intellij.ide.plugins.marketplace.utils.MarketplaceCustomizationService
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceService.Companion.isFunctionalitySupported
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.TestModeFlags
import com.intellij.ui.JBAccountInfoService
import com.intellij.ui.LicensingFacade
import com.intellij.util.UriUtil
import com.intellij.util.application
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XMap
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.nio.file.Path
import java.util.Random

internal const val REGISTRY_KEY_DISABLE_UPDATE_SOURCES_FOR_INTERNAL_USERS =
  "platform.disable.plugin.update.sources.ui.and.filtering.for.internal.users"

/**
 * Erases all data about the repositories from which plugins were downloaded.
 */
@ApiStatus.Internal
fun resetPluginUpdateSources() {
  PluginUpdateSourceServiceImpl.getImplInstance().resetPluginUpdateSources()
}

@State(name = PluginUpdateSourceConfigMerger.PLUGIN_UPDATE_SOURCES_COMPONENT,
       storages = [Storage(PluginUpdateSourceConfigMerger.PLUGIN_UPDATE_SOURCES_CONFIG_FILE_NAME, roamingType = RoamingType.DISABLED)])
internal class PluginUpdateSourceServiceImpl : PluginUpdateSourceService,
                                               SerializablePersistentStateComponent<PluginUpdateSourceServiceImpl.State>(State()) {

  companion object {
    fun getImplInstance(): PluginUpdateSourceServiceImpl = PluginUpdateSourceService.getInstance() as PluginUpdateSourceServiceImpl

    /**
     * Reads plugin update sources before [PluginUpdateSourceService] is available.
     * Use this only during early startup. Normal code should use [PluginUpdateSourceService].
     *
     * Returns an empty map if the file or component is missing.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun readEarly(): Map<PluginId, PluginUpdateSource> = readSources(PathManager.getConfigDir())

    internal fun readSources(configDir: Path): Map<PluginId, PluginUpdateSource> {
      val state = ForeignStateReader.readApplicationState(PluginUpdateSourceServiceImpl::class.java, configDir)
                  ?: return emptyMap()
      return state.sources.entries.associate { entry ->
        PluginId.getId(entry.key) to entry.value.toPluginSourceId()
      }
    }

    internal fun createPreApplicationMarketplaceXmlRepository(): XmlSerializableRepository {
      val host = normalizeHost(null)
      return Repository(host, isMarketplace = true, isNightlyRepository = false).toXmlSerializableRepository()
    }
  }

  override fun getPluginUpdateSourceId(pluginId: PluginId): PluginUpdateSource? {
    if (!isFunctionalitySupported()) {
      return null
    }
    val source = getPersistedPluginUpdateSourceId(pluginId)
    thisLogger().debug { "Requested pluginSourceId for $pluginId: $source" }
    if (source != null) return source
    val plugin = PluginUpdateSourcePluginsProvider.getInstance().getAllPlugins().firstOrNull { it.pluginId == pluginId }
    if (plugin.hasImplicitMarketplaceUpdateSource()) {
      return createMarketplacePluginUpdateSourceId()
    }
    return null
  }

  private fun PluginDescriptor?.hasImplicitMarketplaceUpdateSource(): Boolean =
    when {
      this == null -> false
      !PluginManagerCore.isDevelopedByJetBrains(this) -> false
      isBundled && allowBundledUpdate() -> true
      PluginManagerCore.isUpdatedBundledPlugin(this) -> true
      else -> false
    }

  override fun setPluginUpdateSourceId(pluginId: PluginId, updateSourceId: PluginUpdateSource) {
    if (!isFunctionalitySupported()) {
      return
    }
    thisLogger().info("Set PluginUpdateSourceId of $pluginId to $updateSourceId")
    updateState({ copy(sources = state.sources + (pluginId.idString to updateSourceId.toXmlSerializableRepository())) }) {
      "Plugin source for $pluginId is set to $updateSourceId"
    }
  }

  override fun setPluginUpdateSourceId(plugin: PluginUiModel) {
    setPluginUpdateSourceId(plugin.pluginId, createRepository(plugin))
  }

  override fun erasePluginUpdateSourceId(pluginId: PluginId) {
    if (!isFunctionalitySupported()) {
      return
    }
    updateState({ copy(sources = state.sources - pluginId.idString) }) { "Plugin uninstalled: $pluginId" }
  }

  override fun createMarketplacePluginUpdateSourceId(): PluginUpdateSource {
    return createRepository(null)
  }

  override fun createCustomRepositoryPluginUpdateSourceId(host: String): PluginUpdateSource {
    return createRepository(host)
  }

  override fun getPersistedPluginUpdateSourceId(pluginId: PluginId): PluginUpdateSource? {
    val updateSourceId = state.sources[pluginId.idString]?.toPluginSourceId()
    thisLogger().debug { "Requested persisted pluginSourceId for $pluginId: $updateSourceId" }
    return updateSourceId
  }

  /** Returns the entry that each imported plugin had before, or null when it had no entry. */
  internal fun mergeImportedSources(importedSources: Map<PluginId, PluginUpdateSource>): Map<PluginId, XmlSerializableRepository?> {
    val serializedSources = State.fromSources(importedSources).sources
    // keep the stored entry, because a conversion to PluginUpdateSource can drop the nightly flag
    val previousSources = importedSources.keys.associateWith { state.sources[it.idString] }
    updateState({ copy(sources = sources + serializedSources) }) {
      "Imported plugin update sources for ${importedSources.keys}"
    }
    return previousSources
  }

  internal fun mergeSerializedSources(redefinedSources: Map<PluginId, XmlSerializableRepository?>) {
    if (redefinedSources.isEmpty()) return
    updateState({
      copy(sources = sources.toMutableMap().apply {
        for ((pluginId, source) in redefinedSources) {
          if (source == null) remove(pluginId.idString) else put(pluginId.idString, source)
        }
      })
    }) {
      "Set plugin update sources of ${redefinedSources.keys}"
    }
  }

  fun hasExplicitlySetPluginUpdateSource(pluginId: PluginId): Boolean {
    return getPersistedPluginUpdateSourceId(pluginId) != null
  }

  private fun updateState(
    update: State.() -> State,
    lazyMessage: () -> @NonNls String,
  ) {
    val previousSources = state.sources
    updateState(update)
    if (previousSources != state.sources) {
      application.messageBus.syncPublisher(PluginUpdateSourceListener.TOPIC).sourcesChanged()
    }
    thisLogger().apply {
      if (isTraceEnabled) {
        trace(RuntimeException(lazyMessage()))
      }
      else if (isDebugEnabled) {
        debug(null as Throwable?, lazyMessage)
      }
    }
  }

  override fun getAllSources(): List<PluginUpdateSource> {
    val sources: MutableList<Repository> = RepositoryHelper.getCustomPluginRepositoryHosts()
      .map { createRepository(it) }
      .filter { !it.isMarketplace }
      .distinctBy { it.host }
      .toMutableList()
    sources.add(createRepository(null))
    return sources
  }

  override fun loadState(state: State) {
    if (!isFunctionalitySupported()) {
      // do not lose settings that may have come from monolith runs; just ignore them in split mode
      super.loadState(state)
      return
    }
    thisLogger().debug { "Loading state $state" }
    val installedPlugins = state.sources.toMutableMap()
    //don't lose source information for disabled/not loaded plugins, use PluginManagerCore.plugins
    val installedPluginIds = PluginManagerCore.plugins.map { it.pluginId.idString }.toSet()
    installedPlugins.keys.retainAll(installedPluginIds)
    updateState({ State(installedPlugins) }) {
      "Removed uninstalled plugins on load(): $state"
    }
  }

  internal fun resetPluginUpdateSources() {
    updateState({ State() }) {
      "Erase plugin update sources"
    }
  }

  fun allowUpdateFromMarketplaceWhenApplicable(
    updateSource: PluginUpdateSource,
    plugin: PluginDescriptor,
    safePluginIdList: List<String>,
  ): PluginUpdateSource {
    if (!isInternalUser()) return updateSource
    if (!(updateSource as Repository).isNightlyRepository) return updateSource
    if (!plugin.hasImplicitMarketplaceUpdateSource() && !safePluginIdList.contains(plugin.pluginId.idString)) return updateSource
    return Repository(isMarketplace = true, isNightlyRepository = true,
                      host = MarketplaceCustomizationService.getInstance().getPluginDownloadUrl())
  }

  internal data class State(
    @JvmField @XMap(propertyElementName = "sources", entryTagName = "entry", keyAttributeName = "pluginId")
    val sources: Map<String, XmlSerializableRepository> = emptyMap(),
  ) {
    companion object {
      @Suppress("CustomComponentDestructuringMigration")
      internal fun fromSources(sources: Map<PluginId, PluginUpdateSource>): State {
        return State(sources.entries.associate { (pluginId, source) -> pluginId.idString to source.toXmlSerializableRepository() })
      }
    }
  }
}

@Serializable
private data class Repository(
  val host: @NlsSafe String,
  val isMarketplace: Boolean,
  val isNightlyRepository: Boolean,
) : PluginUpdateSource {

  override val presentableName: @Nls String
    get() = when {
      isMarketplace -> IdeBundle.message("plugin.update.source.presentable.name.marketplace")
      else -> host
    }

  override fun canInstallUpdatesFrom(other: PluginUpdateSource): Boolean {
    if (other !is Repository) return false
    return when {
      isMarketplace && other.isMarketplace -> true
      isNightlyRepository && other.isNightlyRepository -> true
      host == other.host -> true
      else -> false
    }
  }

  override val semanticPriority: Int
    get() {
      var priority = 0
      if (isMarketplace) priority += 2
      if (isNightlyRepository) priority += 1
      return priority
    }
}

@Tag("updateSource")
internal data class XmlSerializableRepository(
  @JvmField @Attribute("host") val hostToSerialize: @NlsSafe String,
  @JvmField @Attribute("isMarketplace") val isMarketplaceToSerialize: Boolean,
  @JvmField @Attribute("isNightlyRepository") val isNightlyRepositoryToSerialize: Boolean,
) {
  @Suppress("unused")
  constructor() : this("", true, false) //for serialization

  fun toPluginSourceId(preserveNightlyFlag: Boolean = false): PluginUpdateSource {
    return Repository(hostToSerialize,
                      isMarketplaceToSerialize,
                      isNightlyRepositoryToSerialize && (preserveNightlyFlag || isInternalUser()))
  }
}

private const val CUSTOM_BUILT_IN_PLUGIN_REPOSITORY_PROPERTY = "intellij.plugins.custom.built.in.repository.url"

private fun createRepository(initialHost: String?): Repository {
  val host = normalizeHost(initialHost)
  val isMarketplace = initialHost == null || MarketplaceChannelUrlService.getInstance().isMarketplaceChannelUrl(host)
  return Repository(host,
                    isMarketplace,
                    isNightlyRepository(host, isInternalUser()))
}

private fun normalizeHost(initialHost: String?): String {
  var host = initialHost ?: MarketplaceCustomizationService.getInstance().getPluginDownloadUrl()
  host = UriUtil.trimParameters(host).trimEnd('/')
  return host
}

internal fun createRepository(model: PluginUiModel): PluginUpdateSource {
  return createRepository(model.repositoryName)
}

internal fun isNightlyRepository(host: String, isInternalMode: Boolean): Boolean {
  if (!isInternalMode) return false
  return System.getProperty(CUSTOM_BUILT_IN_PLUGIN_REPOSITORY_PROPERTY)
    ?.split(',')
    ?.map { normalizeHost(it) }
    ?.contains(host) == true
}

private fun isInternalUser(): Boolean {
  if (TestModeFlags.`is`(FORCE_INTERNAL_USER_FOR_TESTS_IN_PLUGIN_UPDATE_SOURCES)) return true
  val isJetBrainsEmail = JBAccountInfoService.getInstance()?.userData?.email?.endsWith("@jetbrains.com") == true
  val isJetBrainsTeam = LicensingFacade.getInstance()?.licensedTo?.contains("JetBrains Team") == true
  return isJetBrainsEmail || isJetBrainsTeam
}

internal fun isPluginUpdateSourceUIAndFilteringDisabledForInternalUser(): Boolean {
  return Registry.`is`(REGISTRY_KEY_DISABLE_UPDATE_SOURCES_FOR_INTERNAL_USERS, false) && isInternalUser()
}

@ApiStatus.Internal
@TestOnly
val FORCE_INTERNAL_USER_FOR_TESTS_IN_PLUGIN_UPDATE_SOURCES: Key<Boolean> = Key("PluginUpdateSourceService.forceInternalUser")

private fun PluginUpdateSource.toXmlSerializableRepository(): XmlSerializableRepository {
  val repository = this as Repository
  return XmlSerializableRepository(repository.host, repository.isMarketplace, repository.isNightlyRepository)
}

@ApiStatus.Internal
@TestOnly
fun createNightlyPluginUpdateSourceId(): PluginUpdateSource {
  return Repository(host = "someHost${Random().nextInt(Int.MAX_VALUE)}", isMarketplace = false, isNightlyRepository = true)
}

@ApiStatus.Internal
@TestOnly
fun createNightlyAndMarketplacePluginUpdateSourceId(): PluginUpdateSource {
  return Repository(host = "someHost${Random().nextInt(Int.MAX_VALUE)}", isMarketplace = true, isNightlyRepository = true)
}
