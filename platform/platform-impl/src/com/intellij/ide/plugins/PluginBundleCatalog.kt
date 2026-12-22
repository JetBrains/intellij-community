// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.plugins.newui.PluginNodeModelBuilderFactory
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.coroutineToIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.ApiStatus
import java.io.IOException

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
/**
 * The bundle catalog of the application: the installed bundles and the compatible bundles of the configured custom
 * plugin repositories and of the Marketplace, by bundle id. It sends no request before the first [requestLoad]. A
 * Plugins page session loads the plugin bundles on its own.
 */
@ApiStatus.Internal
@Service(Service.Level.APP)
class PluginBundleCatalog(private val coroutineScope: CoroutineScope) {
  private val registry = PluginBundleRegistry()
  private val mutableState = MutableStateFlow<PluginBundleCatalogState>(PluginBundleCatalogState.NotLoaded)
  private val updateMutex = Mutex()

  /** The bundles of the last repository load. */
  @Volatile
  private var repositoryBundles: List<PluginBundleRepositoryEntry> = emptyList()

  /** The current state, then each new one. */
  val state: StateFlow<PluginBundleCatalogState> = mutableState.asStateFlow()

  /** `true` when the Plugins page of this IDE session shows plugin bundles. */
  val isAvailable: Boolean
    get() = UnifiedPluginsPageFeature.bundlesAvailable()

  /** Starts the load in the background when the catalog has no state yet. A second call does nothing. */
  fun requestLoad() {
    if (!mutableState.compareAndSet(PluginBundleCatalogState.NotLoaded, PluginBundleCatalogState.Loading)) return

    coroutineScope.launch(Dispatchers.IO) {
      val result = try {
        loadRepositoryBundles(RepositoryHelper.getCustomPluginRepositoryHosts())
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.info("Cannot load the plugin bundle catalog", e)
        RepositoryBundles(emptyList(), failed = true)
      }

      updateMutex.withLock {
        repositoryBundles = result.bundles
        mutableState.value = PluginBundleCatalogState.Loaded(join(readInstalled(), result.bundles), failed = result.failed)
      }
    }
  }

  /** Reads the installed bundles again, so a new installed record shows. It does nothing before the end of the load. */
  fun refreshInstalled() {
    coroutineScope.launch(Dispatchers.IO) {
      updateMutex.withLock {
        mutableState.update { current ->
          if (current is PluginBundleCatalogState.Loaded) current.copy(bundles = join(readInstalled(), repositoryBundles)) else current
        }
      }
    }
  }

  private fun readInstalled(): List<PluginBundleDescriptor> = try {
    registry.list()
  }
  catch (e: IOException) {
    LOG.warn("Cannot read installed plugin bundles", e)
    emptyList()
  }

  private class RepositoryBundles(val bundles: List<PluginBundleRepositoryEntry>, val failed: Boolean)

  companion object {
    private val LOG = logger<PluginBundleCatalog>()

    fun getInstance(): PluginBundleCatalog = service()

    /**
     * Loads the bundles of each of [repositoryUrls] and of the Marketplace. The load fails only when each source
     * fails. A source that fails is logged, and the other sources still give their bundles.
     *
     * A custom repository comes before the Marketplace, so it keeps a bundle id that the Marketplace also lists. The
     * product publishes its own bundles into its built-in custom repository, and the install must use that one.
     */
    private suspend fun loadRepositoryBundles(repositoryUrls: List<String>): RepositoryBundles {
      val bundles = ArrayList<PluginBundleRepositoryEntry>()
      var sources = 0
      var failures = 0
      for (url in repositoryUrls) {
        sources++
        try {
          bundles.addAll(loadCustomRepositoryBundles(url))
        }
        catch (e: IOException) {
          LOG.info("Cannot load plugin bundles from '$url'", e)
          failures++
        }
      }
      sources++
      try {
        bundles.addAll(PluginBundleRepository.loadMarketplaceBundles())
      }
      catch (e: IOException) {
        LOG.info("Cannot load plugin bundles from the Marketplace", e)
        failures++
      }
      return RepositoryBundles(bundles, failed = failures == sources)
    }

    private suspend fun loadCustomRepositoryBundles(url: String): List<PluginBundleRepositoryEntry> =
      coroutineToIndicator { RepositoryHelper.loadCustomRepository(url, null, it, PluginNodeModelBuilderFactory).bundles() }

    /**
     * Joins [installed] and [repository] by bundle id. An installed bundle gives the name. The first repository of an
     * id gives the repository entry.
     */
    internal fun join(
      installed: List<PluginBundleDescriptor>,
      repository: List<PluginBundleRepositoryEntry>,
    ): Map<String, PluginBundleCatalogEntry> {
      val result = LinkedHashMap<String, PluginBundleCatalogEntry>()
      val entries = repository.distinctBy { it.id }.associateBy { it.id }
      for (descriptor in installed) {
        result[descriptor.id.value] = PluginBundleCatalogEntry(descriptor.id, descriptor.name, descriptor, entries[descriptor.id])
      }
      for (entry in entries.values) {
        result.putIfAbsent(entry.id.value, PluginBundleCatalogEntry(entry.id, entry.name, installed = null, entry))
      }
      return result
    }
  }
}

/** The state of the [PluginBundleCatalog]. */
@ApiStatus.Internal
sealed interface PluginBundleCatalogState {
  /** No load started. */
  data object NotLoaded : PluginBundleCatalogState

  /** The load runs. */
  data object Loading : PluginBundleCatalogState

  /**
   * The load ended. After a failed load, [bundles] holds only the installed bundles.
   *
   * @property bundles the known bundles, by bundle id
   * @property failed `true` when each configured repository failed
   */
  data class Loaded(val bundles: Map<String, PluginBundleCatalogEntry>, val failed: Boolean) : PluginBundleCatalogState
}

/** One known bundle of the [PluginBundleCatalog]. */
@ApiStatus.Internal
class PluginBundleCatalogEntry internal constructor(
  internal val bundleId: PluginBundleId,
  /** The name of the bundle. */
  val name: String,
  /** The installed record of the bundle. */
  internal val installed: PluginBundleDescriptor?,
  /** The record of the bundle in a configured repository. */
  internal val repositoryEntry: PluginBundleRepositoryEntry?,
) {
  /** The id of the bundle. */
  val id: String
    get() = bundleId.value

  /** `true` when the bundle has an installed record. */
  val isInstalled: Boolean
    get() = installed != null

  override fun toString(): String = "PluginBundleCatalogEntry(id=$id, installed=$isInstalled)"
}
