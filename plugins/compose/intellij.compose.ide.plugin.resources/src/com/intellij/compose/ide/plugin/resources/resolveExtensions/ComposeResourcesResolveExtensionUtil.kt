// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.compose.ide.plugin.resources.ResourceType
import com.intellij.compose.ide.plugin.resources.composeResourcesTracer
import com.intellij.compose.ide.plugin.resources.psi.ResourceAccessorItem
import com.intellij.compose.ide.plugin.resources.psi.buildFileText
import com.intellij.compose.ide.plugin.resources.psi.toAccessorFileChunks
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.diagnostic.telemetry.helpers.use
import org.jetbrains.kotlin.name.Name
import java.nio.file.Path
import java.util.TreeMap

internal const val COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY = "compose.resources.light.class.generation.enabled"

/**
 * Checks the registry flag to see if Resolve Extension file generation is enabled.
 */
internal val isResolveExtensionFileGenerationEnabled: Boolean
  get() = Registry.`is`(COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY)

internal fun generateResolveExtensionFileContent(
  project: Project,
  sortedResources: TreeMap<ResourceType, TreeMap<String, List<ResourceAccessorItem>>>,
  composeResourcesDirectoryPath: Path,
  packageName: String,
  sourceSetName: String,
  nameOfResClass: String,
  isPublicResClass: Boolean,
) {
  val contents = sortedResources.toAccessorFileChunks(sourceSetName).map { chunk ->
    ComposeResourcesResolveExtensionFileCacheService.ComposeResourcesResolveExtensionFileCacheEntry(
      fileName = chunk.fileName,
      fileText = composeResourcesTracer.spanBuilder("compose.resources.buildLightClassText").use {
        chunk.buildFileText(packageName, isPublicResClass, nameOfResClass)
      },
      callableNames = chunk.idToResources.keys.mapTo(mutableSetOf(), Name::identifier),
    )
  }

  project.service<ComposeResourcesResolveExtensionFileCacheService>()
    .updateComposeResourcesDirectoryFiles(composeResourcesDirectoryPath, packageName, contents)
}
