// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@TestApplication
@OptIn(ExperimentalCoroutinesApi::class)
internal class UnifiedPluginBundleSourceTest {
  @Test
  fun `custom bundles wait for Marketplace`(@TempDir directory: Path): Unit = runTest {
    fun descriptor(id: String, name: String) =
      """{"id":"$id","name":"$name","vendor":"Team","version":"1.0","description":""}"""

    fun entry(id: String, name: String, repository: String?): PluginBundleRepositoryEntry {
      val file = directory.resolve("$name.json")
      file.writeText(descriptor(id, name))
      return PluginBundleRepositoryEntry(
        id = PluginBundleId(id),
        name = name,
        vendor = "Team",
        version = "1.0",
        buildRange = null,
        included = emptyList(),
        recommended = emptyList(),
        replaces = null,
        repositoryUrl = repository,
        descriptorUri = file.toUri(),
      )
    }

    val repository = "https://example.com/plugins.xml"
    val marketplace = entry("shared", "Marketplace Bundle", null)
    val duplicate = entry("shared", "Custom Copy", repository)
    val custom = entry("custom", "Custom Bundle", repository)
    val registry = PluginBundleRegistry(directory)
    assertThat(registry.registerIfAbsent(PluginBundleDescriptorFile.read(descriptor("installed", "Installed Bundle").byteInputStream()))).isTrue()
    val marketplaceResponse = CompletableDeferred<List<PluginBundleRepositoryEntry>>()
    val source = UnifiedPluginBundleSource(
      scope = backgroundScope,
      registry = registry,
      catalog = flowOf(listOf(duplicate, custom)),
      loadMarketplaceBundles = marketplaceResponse::await,
      loadMarketplaceMembers = { emptyList() },
    )
    source.start()
    runCurrent()
    assertThat(source.state.value.map { it.name }).containsExactly("Installed Bundle")

    val firstWithCustom = backgroundScope.async(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
      source.state.first { items -> items.any { it.id == custom.id } }
    }
    marketplaceResponse.complete(listOf(marketplace))
    val bundles = withContext(Dispatchers.Default) {
      withTimeout(5.seconds) { firstWithCustom.await() }
    }
    assertThat(bundles.map { it.name }).containsExactly("Installed Bundle", "Marketplace Bundle", "Custom Bundle")
  }
}
