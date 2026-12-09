// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(KaPlatformInterface::class)

package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.compose.ide.plugin.resources.ComposeResourcesDataProvider
import com.intellij.compose.ide.plugin.resources.composeResourcesTracer
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.components.Service
import com.intellij.platform.diagnostic.telemetry.helpers.use
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleStateModificationKind
import org.jetbrains.kotlin.analysis.api.platform.modification.publishModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.idea.base.projectStructure.openapiModule
import org.jetbrains.kotlin.idea.util.publishModuleOutOfBlockModificationEvent
import org.jetbrains.kotlin.name.Name
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

@Service(Service.Level.PROJECT)
internal class ComposeResourcesResolveExtensionFileCacheService(private val scope: CoroutineScope) {

  /** Key: module name -> [ModuleCacheEntry]. Holds only the modules with a Compose resources directory. */
  internal val moduleCache = ConcurrentHashMap<String, ModuleCacheEntry>()

  private val moduleCacheLock = Any()

  /**
   * Module cache entry: ensures K2 analysis gets the same extension instances for a given module.
   * Also stores the KaSourceModule needed for invalidation and the [ComposeResourcesResolveExtensionFile] files of the module.
   */
  internal data class ModuleCacheEntry(
    val extensions: List<ComposeResourcesResolveExtension>,
    val module: KaSourceModule,
    val composeResourcesDirectoryPath: Path,
    val files: List<ComposeResourcesResolveExtensionFile>,
  )

  /**
   * Stores content state for one ComposeResourcesResolveExtensionFile file
   */
  internal data class ComposeResourcesResolveExtensionFileCacheEntry(
    val fileName: String,
    val fileText: String,
    val callableNames: Set<Name>,
  )

  /**
   * Returns the cached resolve extensions for [module], or creates and caches them atomically.
   * A new entry has no files until the accessors generation sets them.
   */
  internal fun getOrCreateModuleExtensions(
    module: KaSourceModule,
  ): List<ComposeResourcesResolveExtension> {
    moduleCache[module.name]?.let { return it.extensions }

    val composeData = ComposeResourcesDataProvider.findProviderForProject(module.project)
                        ?.getComposeDataForModule(module.openapiModule)
                      ?: return emptyList()

    synchronized(moduleCacheLock) {
      moduleCache[module.name]?.let { return it.extensions }

      val extensions = listOf(
        ComposeResourcesResolveExtension(
          composeData.packageOfResClass,
          module.name,
          module.openapiModule,
        )
      )
      val entry = ModuleCacheEntry(extensions, module, composeData.directoryPath, files = emptyList())
      moduleCache[module.name] = entry

      return entry.extensions
    }
  }

  /**
   * Sets the files with [contents] in [packageName] for all modules that use the Compose resources directory
   * at [composeResourcesDirectoryPath].
   * Then invalidates K2 analysis caches of these modules so [ComposeResourcesResolveExtension.getKtFiles] gets called again.
   */
  internal fun updateComposeResourcesDirectoryFiles(
    composeResourcesDirectoryPath: Path,
    packageName: String,
    contents: List<ComposeResourcesResolveExtensionFileCacheEntry>,
  ): Unit = composeResourcesTracer.spanBuilder("compose.resources.updateLightClassCache").use {
    val updatedEntries = synchronized(moduleCacheLock) {
      moduleCache.values
        .filter { it.composeResourcesDirectoryPath == composeResourcesDirectoryPath }
        .map { entry ->
          val files = contents.map { ComposeResourcesResolveExtensionFile(packageName, it) }
          moduleCache[entry.module.name] = entry.copy(files = files)
          entry
        }
    }
    invalidateModulesForAnalysis(updatedEntries, contents.isEmpty())
  }

  private fun invalidateModulesForAnalysis(entries: List<ModuleCacheEntry>, empty: Boolean) {
    if (entries.isEmpty()) return
    scope.launch {
      backgroundWriteAction {
        entries.forEach { entry ->
          val openapiModule = entry.module.openapiModule
          if (!openapiModule.isDisposed) {
            if (entry.files.isEmpty() != empty) {
              entry.module.publishModuleStateModificationEvent(KotlinModuleStateModificationKind.UPDATE)
            }
            openapiModule.publishModuleOutOfBlockModificationEvent()
          }
        }
      }
    }
  }

  /**
   * Clears the module cache entirely and publishes an out-of-block modification event for every cached
   * module.
   */
  fun clearAll(onCleared: suspend () -> Unit) {
    scope.launch {
      backgroundWriteAction {
        val cachedModules = synchronized(moduleCacheLock) {
          moduleCache.values.map { it.module }.also { moduleCache.clear() }
        }
        cachedModules.forEach { module ->
          val openapiModule = module.openapiModule
          if (!openapiModule.isDisposed) {
            openapiModule.publishModuleOutOfBlockModificationEvent()
          }
        }
      }
      onCleared()
    }
  }

}
