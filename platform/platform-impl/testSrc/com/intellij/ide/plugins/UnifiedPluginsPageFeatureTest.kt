// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.platform.pluginSystem.testFramework.PluginSetTestBuilder
import com.intellij.platform.productMode.ProductMode
import com.intellij.platform.testFramework.plugins.installAt
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.platform.testFramework.plugins.pluginAlias
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@TestApplication
internal class UnifiedPluginsPageFeatureTest {
  @Test
  fun `bundles require the standalone unified product`(@TempDir directory: Path) {
    val noAlias = PluginSetTestBuilder.fromDescriptors { emptyList() }.build(configureClassLoaders = false)
    assertThat(UnifiedPluginsPageFeature.bundlesAvailable(noAlias)).isFalse()
    plugin("unified.product") { pluginAlias("com.intellij.modules.jetbrains.unified") }.installAt(directory)

    for (mode in ProductMode.entries) {
      val plugins = PluginSetTestBuilder.fromPath(directory).withProductMode(mode).build(configureClassLoaders = false)
      assertThat(UnifiedPluginsPageFeature.bundlesAvailable(plugins)).describedAs(mode.id)
        .isEqualTo(mode == ProductMode.MONOLITH || mode == ProductMode.LIGHT_MONOLITH)
    }
  }

  @Test
  @RegistryKey(key = UnifiedPluginsPageFeature.STANDALONE_DIALOG_REGISTRY_KEY, value = "true")
  fun `standalone dialog is available when its switch is enabled`() {
    assertThat(UnifiedPluginsPageFeature.isStandaloneDialogEnabled()).isTrue()
  }

  @Test
  @RegistryKey(key = UnifiedPluginsPageFeature.STANDALONE_DIALOG_REGISTRY_KEY, value = "false")
  fun `standalone dialog switch restores the Settings route`() {
    assertThat(UnifiedPluginsPageFeature.isStandaloneDialogEnabled()).isFalse()
  }

  @Test
  fun `density variant uses 32 pixel icons by default`() {
    assertThat(UnifiedPluginsPageFeature.densityVariant()).isEqualTo(UnifiedPluginsPageDensityVariant.Icons32)
  }

  @Test
  @RegistryKey(
    key = UnifiedPluginsPageFeature.DENSITY_REGISTRY_KEY,
    value = "[Baseline|32 px icons*|2 preview rows]",
  )
  fun `density variant selects 32 pixel icons`() {
    val variant = UnifiedPluginsPageFeature.densityVariant()

    assertThat(variant).isEqualTo(UnifiedPluginsPageDensityVariant.Icons32)
    assertThat(variant.pluginIconScale).isEqualTo(0.8f)
    assertThat(variant.collapsedItemLimit).isEqualTo(3)
    assertThat(variant.compactRows).isTrue()
  }

  @Test
  @RegistryKey(
    key = UnifiedPluginsPageFeature.DENSITY_REGISTRY_KEY,
    value = "[Baseline|32 px icons|2 preview rows*]",
  )
  fun `density variant selects two preview rows`() {
    val variant = UnifiedPluginsPageFeature.densityVariant()

    assertThat(variant).isEqualTo(UnifiedPluginsPageDensityVariant.TwoPreviewRows)
    assertThat(variant.pluginIconScale).isEqualTo(1.0f)
    assertThat(variant.collapsedItemLimit).isEqualTo(2)
    assertThat(variant.compactRows).isFalse()
  }
}
