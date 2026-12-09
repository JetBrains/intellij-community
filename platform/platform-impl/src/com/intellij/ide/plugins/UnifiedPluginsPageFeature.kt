// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.registry.RegistryManager

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal object UnifiedPluginsPageFeature {
  const val STANDALONE_DIALOG_REGISTRY_KEY: String = "plugin.manager.unified.page.standalone.dialog"
  const val DENSITY_REGISTRY_KEY: String = "plugin.manager.unified.page.density.options"

  fun isStandaloneDialogEnabled(): Boolean = RegistryManager.getInstance().`is`(STANDALONE_DIALOG_REGISTRY_KEY)

  fun bundlesAvailable(plugins: PluginSet? = PluginManagerCore.getPluginSetOrNull()): Boolean {
    if (plugins == null) return false
    return plugins.initContext.productMode.isMonolithProcess &&
           plugins.isPluginEnabled(PluginId.getId("com.intellij.modules.jetbrains.unified"))
  }

  fun densityVariant(): UnifiedPluginsPageDensityVariant {
    val value = RegistryManager.getInstance().get(DENSITY_REGISTRY_KEY)
    return when {
      value.isOptionEnabled("32 px icons") -> UnifiedPluginsPageDensityVariant.Icons32
      value.isOptionEnabled("2 preview rows") -> UnifiedPluginsPageDensityVariant.TwoPreviewRows
      else -> UnifiedPluginsPageDensityVariant.Baseline
    }
  }
}

internal enum class UnifiedPluginsPageDensityVariant(
  val pluginIconScale: Float,
  val collapsedItemLimit: Int,
  val compactRows: Boolean,
) {
  Baseline(pluginIconScale = 1.0f, collapsedItemLimit = 3, compactRows = false),
  Icons32(pluginIconScale = 0.8f, collapsedItemLimit = 3, compactRows = true),
  TwoPreviewRows(pluginIconScale = 1.0f, collapsedItemLimit = 2, compactRows = false),
}
