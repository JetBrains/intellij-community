// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.ide.plugins.api.PluginDto
import com.intellij.ide.plugins.newui.PluginInstallationState
import com.intellij.ide.plugins.newui.PluginRowInput
import com.intellij.ide.plugins.newui.SearchQueryParser
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.updateSettings.impl.PluginUpdateExclusionService
import com.intellij.openapi.updateSettings.impl.PluginUpdateExclusionService.Exclusion
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceService
import com.intellij.openapi.updateSettings.impl.getPresentableName
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKey(key = "platform.enable.plugin.update.mode.feature", value = "true")
@RegistryKey(key = "platform.enable.plugin.update.source.feature", value = "true")
@RegistryKey(key = "platform.disable.plugin.update.sources.ui.and.filtering.for.internal.users", value = "false")
@RegistryKey(key = "platform.make.plugin.update.source.visible.in.ui", value = "true")
internal class UnifiedPluginGetsUpdatesFilterTest {
  private val exclusions = PluginUpdateExclusionService()
  private val automatic = plugin("automatic")
  private val manual = plugin("manual")
  private val ignored = plugin("ignored")
  private val disabled = plugin("disabled").apply { isEnabled = false }
  private val known = plugin("known")
  private val bundled = plugin("bundled").apply {
    isBundled = true
    allowBundledUpdate = true
  }
  private val fixed = plugin("fixed").apply {
    isBundled = true
    allowBundledUpdate = false
  }
  private val ignoredBundled = plugin("ignored.bundled").apply {
    isBundled = true
    allowBundledUpdate = true
  }

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    ApplicationManager.getApplication().replaceService(PluginUpdateExclusionService::class.java, exclusions, disposable)
    exclusions.setExcluded(manual.pluginId, Exclusion.FromAutoUpdate)
    exclusions.setExcluded(ignored.pluginId, Exclusion.FromUpdate)
    exclusions.setExcluded(ignoredBundled.pluginId, Exclusion.FromUpdate)
  }

  @Test
  fun `installed parser recognizes getsUpdates without a text query`() {
    val parser = SearchQueryParser.Installed("/getsUpdates")

    assertThat(parser.getsUpdates).isTrue()
    assertThat(parser.attributes).isTrue()
    assertThat(parser.searchQuery).isNull()
  }

  @Test
  fun `getsUpdates includes only local plugins that allow updates`() {
    assertThat(exclusions.getExclusion(fixed.pluginId)).isNull()
    assertThat(search("/bundled")).contains("fixed")
    assertThat(search("/getsUpdates"))
      .containsExactlyInAnyOrder("automatic", "manual", "disabled", "known", "bundled")
    assertThat(search("/getsUpdates /disabled")).containsExactly("disabled")
    assertThat(search("/getsUpdates /enabled"))
      .containsExactlyInAnyOrder("automatic", "manual", "known", "bundled")
  }

  @Test
  fun `getsUpdates combines with the unknown source without changing the source filter`() {
    val sourceQuery = "/updatesFrom:" + SearchQueryParser.wrapAttribute(null.getPresentableName())

    assertThat(search("$sourceQuery /getsUpdates"))
      .containsExactlyInAnyOrder("automatic", "manual", "disabled", "bundled")
    assertThat(search(sourceQuery))
      .containsExactlyInAnyOrder("automatic", "manual", "ignored", "disabled", "bundled", "ignored.bundled")
  }

  @Test
  fun `getsUpdates uses the current update exclusions`() {
    exclusions.setExcluded(automatic.pluginId, Exclusion.FromUpdate)
    assertThat(search("/getsUpdates")).doesNotContain("automatic")

    exclusions.setExcluded(automatic.pluginId, Exclusion.FromAutoUpdate)
    assertThat(search("/getsUpdates")).contains("automatic")

    exclusions.setExcluded(automatic.pluginId, null)
    assertThat(search("/getsUpdates")).contains("automatic")
  }

  private fun search(query: String): List<String> {
    val knownSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    val localState = UnifiedPluginLocalSourceState(
      sections = listOf(
        PluginSectionState(
          PluginSectionId.Installed,
          items = listOf(automatic, manual, ignored, disabled).map(::item) + item(known, knownSource),
        ),
        PluginSectionState(PluginSectionId.Bundled, items = listOf(bundled, fixed, ignoredBundled).map(::item)),
      ),
      listModelData = PluginListModelData.EMPTY,
      mayEstablishSelection = true,
    )
    return composeUnifiedPluginsPageSourceState(PluginsQueryState(query, query), localState)
      .sections.flatMap { section -> section.items.map { it.pluginId.idString } }
  }

  private fun item(model: PluginDto, source: PluginUpdateSource? = null): PluginItemState {
    return PluginItemState(
      pluginId = model.pluginId,
      name = model.name,
      modelHandle = PluginItemModelHandle(model),
      rowInput = PluginRowInput(
        installedPlugin = model,
        installationState = PluginInstallationState(true),
        errors = emptyList(),
        updateDescriptor = null,
        enabled = model.isEnabled,
        restrictedByProduct = false,
      ),
      updateSourceId = source,
    )
  }

  private fun plugin(id: String): PluginDto = PluginDto(id, PluginId.getId(id))
}
