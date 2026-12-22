// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class PluginBundleCatalogTest {
  @Test
  fun `an installed bundle gives the name and the first repository of an id gives the repository entry`() {
    val installed = descriptor("go", "Installed Go")
    val first = entry("go", "Repository Go", FIRST)
    val second = entry("go", "Other Go", SECOND)
    val ruby = entry("ruby", "Ruby", SECOND)

    val bundles = PluginBundleCatalog.join(listOf(installed), listOf(first, second, ruby))

    assertThat(bundles.keys).containsExactly("go", "ruby")
    assertThat(bundles.getValue("go").name).isEqualTo("Installed Go")
    assertThat(bundles.getValue("go").isInstalled).isTrue()
    assertThat(bundles.getValue("go").repositoryEntry).isSameAs(first)
    assertThat(bundles.getValue("ruby").name).isEqualTo("Ruby")
    assertThat(bundles.getValue("ruby").isInstalled).isFalse()
  }

  private fun descriptor(id: String, name: String) = PluginBundleDescriptor(
    id = PluginBundleId(id), name = name, vendor = "JetBrains", version = "1.0", description = "",
    buildRange = PluginBundleBuildRange(null, null), included = emptyList(), recommended = emptyList(),
    icon = null, productCode = null, replaces = null,
  )

  private fun entry(id: String, name: String, repositoryUrl: String) = PluginBundleRepositoryEntry(
    id = PluginBundleId(id), name = name, vendor = "JetBrains", version = "1.0",
    buildRange = PluginBundleBuildRange(null, null), included = emptyList(), recommended = emptyList(), replaces = null,
    repositoryUrl = repositoryUrl, descriptorUri = URI.create("$repositoryUrl/$id.json"),
  )
}

private const val FIRST = "https://first.example.com/plugins.xml"
private const val SECOND = "https://second.example.com/plugins.xml"
