// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.impl.providers

// @spec ../../../../../../../../../spec/file-layers.spec.md

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.platform.settings.v2.LayerData
import com.intellij.platform.settings.v2.LayerLocality
import com.intellij.platform.settings.v2.LayerProvider
import com.intellij.platform.settings.v2.SaveResult
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsContextKind
import com.intellij.platform.settings.v2.SettingsContextKindRange
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.impl.AppSettingsContext
import com.intellij.platform.settings.v2.impl.ProjectSettingsContext

/**
 * Provides the project layer. It forwards each operation to the [ProjectLayerProviderDelegate] of the project of the
 * context. By default that is [ProjectLayerService], which keeps a `.jetbrains/project.settings.json` per project. A
 * product mode with no project config files registers a [SupersedingProjectLayerProviderDelegate] (ADR 00SB2Z).
 */
internal class ProjectLayerProvider : LayerProvider {
  override val contextKindRange: SettingsContextKindRange = SettingsContextKindRange(SettingsContextKind.PROJECT, SettingsContextKind.PROJECT)

  override fun availableLocalities(context: SettingsContext): Set<LayerLocality> =
    delegateOf(context)?.availableLocalities(context) ?: emptySet()

  // No delegate means the project of the storage context is closed, so there is nothing left to store into.
  override suspend fun writeData(
    storageContext: SettingsContext,
    locality: LayerLocality,
    slices: Map<SettingsContext, MapValue>,
  ): SaveResult =
    delegateOf(storageContext)?.writeData(storageContext, locality, slices) ?: SaveResult.DROPPED

  override suspend fun requestData(scopeContext: SettingsContext): List<LayerData> {
    val projects: List<Project> = when (val context = scopeContext.realContext) {
      is AppSettingsContext -> ProjectManager.getInstance().openProjects.toList()
      is ProjectSettingsContext -> listOfNotNull(context.project)
      else -> emptyList()
    }
    return collectFromProjects(projects) { ProjectLayerProviderDelegate.getInstance(it).requestData(scopeContext) }
  }

  /** Returns the delegate of the open project of [context] when it is a project context, else `null`. */
  private fun delegateOf(context: SettingsContext): ProjectLayerProviderDelegate? =
    (context.realContext as? ProjectSettingsContext)?.project?.let(ProjectLayerProviderDelegate::getInstance)
}
