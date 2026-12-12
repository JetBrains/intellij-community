// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.compose.ide.plugin.resources.ComposeResourcesData
import com.intellij.compose.ide.plugin.resources.ComposeResourcesModule
import com.intellij.compose.ide.plugin.resources.ResourceType
import com.intellij.compose.ide.plugin.resources.psi.ResourceAccessorItem
import com.intellij.compose.ide.plugin.resources.psi.buildFileText
import com.intellij.compose.ide.plugin.resources.psi.toAccessorFileChunks
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.idea.base.projectStructure.KaSourceModuleKind
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModule
import org.jetbrains.kotlin.name.Name
import java.util.TreeMap

internal const val COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY = "compose.resources.light.class.generation.enabled"

/**
 * Checks the registry flag to see if Resolve Extension file generation is enabled.
 */
internal val isResolveExtensionFileGenerationEnabled: Boolean
  get() = Registry.`is`(COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY)

@RequiresReadLock
internal fun ComposeResourcesModule.findKaSourceModule(project: Project): KaSourceModule? {
  val kind = if (isTest) KaSourceModuleKind.TEST else KaSourceModuleKind.PRODUCTION
  return ModuleManager.getInstance(project).findModuleByName(name)?.toKaSourceModule(kind)
}

internal suspend fun generateResolveExtensionFileContent(
  project: Project,
  sortedResources: TreeMap<ResourceType, TreeMap<String, List<ResourceAccessorItem>>>,
  data: ComposeResourcesData,
) {
  val module = readAction { data.sourceModule?.findKaSourceModule(project) } ?: return
  val packageName = data.packageOfResClass
  val isPublicResClass = data.isPublicResClass
  val nameOfResClass = data.nameOfResClass
  val files = sortedResources.toAccessorFileChunks(data.accessorsQualifier).map { chunk ->
    ComposeResourcesResolveExtensionFile(
      fileName = chunk.fileName,
      callableNames = chunk.idToResources.keys.mapTo(mutableSetOf(), Name::identifier),
      packageName = packageName,
    ) {
      chunk.buildFileText(packageName, isPublicResClass, nameOfResClass)
    }
  }

  project.service<ComposeResourcesResolveExtensionFileCacheService>().updateComposeResourcesDirectoryFiles(module, packageName, files)
}
