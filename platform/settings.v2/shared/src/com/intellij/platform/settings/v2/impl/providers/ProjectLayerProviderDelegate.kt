// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.impl.providers

// @spec ../../../../../../../../../spec/file-layers.spec.md

import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import com.intellij.platform.settings.v2.LayerData
import com.intellij.platform.settings.v2.LayerLocality
import com.intellij.platform.settings.v2.SaveResult
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import org.jetbrains.annotations.ApiStatus

/**
 * Supplies and stores the project layer of one project for [ProjectLayerProvider] (ADR 00SB2Z). The provider forwards
 * these operations to the delegate of the project of the context, see [getInstance]. [ProjectLayerService] is the
 * default delegate, which reads and writes the project config files.
 */
@ApiStatus.Internal
interface ProjectLayerProviderDelegate {
  /** Returns the localities of the project layer that take a write at [context]. See [ProjectLayerProvider.availableLocalities]. */
  fun availableLocalities(context: SettingsContext): Set<LayerLocality>

  /** Returns the project layers of the project for [scopeContext]. See [ProjectLayerProvider.requestData]. */
  suspend fun requestData(scopeContext: SettingsContext): List<LayerData>

  /**
   * Stores the [slices] of the [locality] layer at [storageContext].
   *
   * @return [SaveResult.SAVED] when the layer is stored, or [SaveResult.DROPPED] when it has no place. The vault then
   *   removes the slices from the model (ADR 0150).
   */
  suspend fun writeData(storageContext: SettingsContext, locality: LayerLocality, slices: Map<SettingsContext, MapValue>): SaveResult

  companion object {
    /**
     * Returns the [SupersedingProjectLayerProviderDelegate] of [project] when a product mode registers one, else the
     * [ProjectLayerService] of [project].
     */
    fun getInstance(project: Project): ProjectLayerProviderDelegate =
      project.serviceOrNull<SupersedingProjectLayerProviderDelegate>() ?: project.service<ProjectLayerService>()

    /**
     * Returns whether a product mode registers a [SupersedingProjectLayerProviderDelegate] for [project]. It creates no
     * service instance.
     */
    fun isSuperseded(project: Project): Boolean =
      (project as ComponentManagerEx).getServiceImplementation(SupersedingProjectLayerProviderDelegate::class.java) != null
  }
}

/**
 * Marks a project service that supersedes [ProjectLayerService] as the [ProjectLayerProviderDelegate] of a project. Only
 * a product mode that keeps no project config files registers it, as a plain service with no `overrides`. A module with
 * a service override cannot load at the upgrade of a light session to a frontend (ADR 0179).
 */
@ApiStatus.Internal
interface SupersedingProjectLayerProviderDelegate : ProjectLayerProviderDelegate
