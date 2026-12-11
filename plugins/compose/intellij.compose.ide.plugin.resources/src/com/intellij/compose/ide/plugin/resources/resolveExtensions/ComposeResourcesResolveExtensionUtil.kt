// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.compose.ide.plugin.resources.ResourceType
import com.intellij.compose.ide.plugin.resources.composeResourcesTracer
import com.intellij.compose.ide.plugin.resources.psi.ResourceAccessorItem
import com.intellij.compose.ide.plugin.resources.psi.appendSingleAccessorFileText
import com.intellij.compose.ide.plugin.resources.psi.composeResourcesResolveExtensionFileImportsText
import com.intellij.compose.ide.plugin.resources.psi.uppercaseFirstChar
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

private const val ITEMS_PER_RESOLVE_EXTENSION_FILE_LIMIT = 100

/**
 * Generates the content of all ComposeResourcesResolveExtensionFile files.
 * Splits the accessors into files the same way as the Gradle plugin: one file per [ITEMS_PER_RESOLVE_EXTENSION_FILE_LIMIT] accessors of one type.
 * Puts the files in the cache entries of the modules that use [composeResourcesDirectoryPath], and invalidates these modules.
 */
internal fun generateResolveExtensionFileContent(
  project: Project,
  sortedResources: TreeMap<ResourceType, TreeMap<String, List<ResourceAccessorItem>>>,
  composeResourcesDirectoryPath: Path,
  packageName: String,
  sourceSetName: String,
  nameOfResClass: String,
  isPublicResClass: Boolean,
) {
  val visibilityModifier = if (isPublicResClass) "public" else "internal"

  val contents = sortedResources.flatMap { (type, idToResources) ->
    idToResources.keys.chunked(ITEMS_PER_RESOLVE_EXTENSION_FILE_LIMIT).mapIndexed { index, resourceNames ->
      val fileText = composeResourcesTracer.spanBuilder("compose.resources.buildLightClassText").use {
        buildString {
          appendLine(composeResourcesResolveExtensionFileImportsText(packageName, type))
          appendLine()
          resourceNames.forEach { resourceName ->
            appendSingleAccessorFileText(
              visibilityModifier,
              nameOfResClass,
              type,
              resourceName,
              idToResources.getValue(resourceName)
            )
          }
        }
      }
      ComposeResourcesResolveExtensionFileCacheService.ComposeResourcesResolveExtensionFileCacheEntry(
        fileName = type.accessorName.uppercaseFirstChar() + index + "." + sourceSetName + ".kt",
        fileText = fileText,
        callableNames = resourceNames.mapTo(mutableSetOf(), Name::identifier),
      )
    }
  }

  project.service<ComposeResourcesResolveExtensionFileCacheService>()
    .updateComposeResourcesDirectoryFiles(composeResourcesDirectoryPath, packageName, contents)
}
