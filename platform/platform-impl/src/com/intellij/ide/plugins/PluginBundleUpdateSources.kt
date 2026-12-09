// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@Service(Service.Level.APP)
@State(name = "PluginBundleUpdateSources", storages = [Storage("pluginBundleUpdateSources.xml", roamingType = RoamingType.DISABLED)])
internal class PluginBundleUpdateSources : SerializablePersistentStateComponent<PluginBundleUpdateSources.State>(State()) {
  operator fun get(id: PluginBundleId): Entry? = state.sources.firstOrNull { it.id == id.value }

  operator fun set(id: PluginBundleId, repositoryUrl: String?) {
    require(repositoryUrl == null || repositoryUrl.isNotBlank()) { "The repository URL must contain text" }
    val entry = Entry(id.value, repositoryUrl)
    updateState { current -> current.copy(sources = current.sources.filterNot { it.id == id.value } + entry) }
  }

  fun remove(id: PluginBundleId) {
    updateState { current -> current.copy(sources = current.sources.filterNot { it.id == id.value }) }
  }

  internal data class State(
    @JvmField @XCollection(style = XCollection.Style.v2)
    val sources: List<Entry> = emptyList(),
  )

  @Tag("source")
  internal data class Entry(
    @JvmField @Attribute val id: String = "",
    /** A null repository URL identifies Marketplace. */
    @JvmField @Attribute val repositoryUrl: String? = null,
  )
}
