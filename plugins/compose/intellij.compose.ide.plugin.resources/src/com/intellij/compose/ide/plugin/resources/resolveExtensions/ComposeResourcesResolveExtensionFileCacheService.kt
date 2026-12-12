// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(KaPlatformInterface::class)

package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.compose.ide.plugin.resources.ComposeResourcesDataProvider
import com.intellij.compose.ide.plugin.resources.composeResourcesTracer
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.components.Service
import com.intellij.platform.diagnostic.telemetry.helpers.useWithScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleStateModificationKind
import org.jetbrains.kotlin.analysis.api.platform.modification.publishModuleOutOfBlockModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.publishModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.idea.base.projectStructure.openapiModule
import java.util.concurrent.ConcurrentHashMap

@Service(Service.Level.PROJECT)
internal class ComposeResourcesResolveExtensionFileCacheService(private val scope: CoroutineScope) {

  private val moduleCache = ConcurrentHashMap<String, ModuleCacheEntry>()

  private class ModuleCacheEntry(val module: KaSourceModule, packageName: String) {
    val extensions = listOf(ComposeResourcesResolveExtension(packageName, module.name, module.openapiModule))

    @Volatile
    var files: List<ComposeResourcesResolveExtensionFile>? = null
  }

  internal fun getOrCreateModuleExtensions(module: KaSourceModule): List<ComposeResourcesResolveExtension> {
    moduleCache[module.name]?.let { return it.extensions }
    val data = ComposeResourcesDataProvider.findProviderForProject(module.project)
                 ?.getComposeDataForModule(module.openapiModule) ?: return emptyList()
    if (data.sourceModule?.name != module.name) return emptyList()
    return moduleCache.computeIfAbsent(module.name) { ModuleCacheEntry(module, data.packageOfResClass) }.extensions
  }

  /** Returns null until generation succeeds, and an empty list after the last resource is removed. */
  fun getComposeResourcesDirectoryFiles(name: String): List<ComposeResourcesResolveExtensionFile>? =
    moduleCache[name]?.files

  internal suspend fun updateComposeResourcesDirectoryFiles(
    module: KaSourceModule,
    packageName: String,
    files: List<ComposeResourcesResolveExtensionFile>,
  ): Unit = composeResourcesTracer.spanBuilder("compose.resources.updateLightClassCache").useWithScope {
    backgroundWriteAction {
      val entry = moduleCache.computeIfAbsent(module.name) { ModuleCacheEntry(module, packageName) }
      val previous = entry.files
      entry.files = files
      if (previous == null) {
        module.publishModuleStateModificationEvent(KotlinModuleStateModificationKind.UPDATE)
      }
      module.publishModuleOutOfBlockModificationEvent()
    }
  }

  fun clearAll(onCleared: suspend () -> Unit) {
    scope.launch {
      backgroundWriteAction {
        val entries = moduleCache.values.toList()
        moduleCache.clear()
        for (entry in entries) {
          if (!entry.module.openapiModule.isDisposed) {
            entry.module.publishModuleStateModificationEvent(KotlinModuleStateModificationKind.UPDATE)
            entry.module.publishModuleOutOfBlockModificationEvent()
          }
        }
      }
      onCleared()
    }
  }
}
