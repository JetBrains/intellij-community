// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.util.xmlb.XmlSerializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class PluginBundleUpdateSourcesTest {
  @Test
  fun `restores update sources by bundle ID`() {
    val go = PluginBundleId("go")
    val ruby = PluginBundleId("ruby")
    val rust = PluginBundleId("rust")
    val sources = PluginBundleUpdateSources()
    assertThat(sources[go]).isNull()
    val goRepository = "https://repo.example.com/index.xml?channel=stable&region=eu"
    sources[go] = goRepository
    sources[ruby] = "https://repo.example.com/index.xml?channel=nightly"
    sources[rust] = null

    val saved = XmlSerializer.serialize(sources.getState())
    val restored = PluginBundleUpdateSources()
    restored.loadState(XmlSerializer.deserialize(saved, PluginBundleUpdateSources.State::class.java))
    assertThat(restored[go]?.repositoryUrl).isEqualTo(goRepository)
    assertThat(restored[ruby]).isEqualTo(sources[ruby])
    assertThat(restored[rust]).isNotNull()
    assertThat(restored[rust]?.repositoryUrl).isNull()

    restored[go] = "https://other.example.com/index.xml"
    restored.remove(ruby)
    assertThat(restored[go]?.repositoryUrl).isEqualTo("https://other.example.com/index.xml")
    assertThat(restored[ruby]).isNull()
  }
}
