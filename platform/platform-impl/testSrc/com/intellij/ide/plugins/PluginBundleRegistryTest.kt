// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.util.BuildNumber
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.io.path.writeText

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class PluginBundleRegistryTest {
  @TempDir
  lateinit var configDir: Path

  private val directory get() = configDir.resolve("plugin-bundles")

  @Test
  fun `returns an empty registry before first registration`() {
    val registry = PluginBundleRegistry(configDir)
    val bundle = bundle()

    assertThat(registry.list()).isEmpty()
    assertThat(registry[bundle.descriptor.id]).isNull()
    assertThat(registry.replace(bundle)).isFalse()
    assertThat(registry.remove(bundle.descriptor.id)).isFalse()
    assertThat(directory).doesNotExist()
  }

  @Test
  fun `restores the downloaded descriptor file byte for byte across restarts`() {
    val content = bundleContent(BUNDLE_ID, "1.0")
    val original = PluginBundleDescriptorFile.read(content.inputStream())
    assertThat(PluginBundleRegistry(configDir).registerIfAbsent(original)).isTrue()
    val installed = directory.resolve("go.json")
    assertThat(Files.readAllBytes(installed)).isEqualTo(content)

    val registry = PluginBundleRegistry(configDir)
    val restored = registry[original.descriptor.id]!!
    assertThat(restored).isEqualTo(original.descriptor)
    assertThat(restored.isCompatibleWith(BuildNumber.fromString("272.100")!!)).isFalse()
    assertThat(registry.list().map { it.id }).containsExactly(original.descriptor.id)
  }

  @Test
  fun `requires explicit replacement for an installed bundle`() {
    val original = bundle()
    val content = bundleContent(BUNDLE_ID, "2.0")
    val updated = PluginBundleDescriptorFile.read(content.inputStream())
    val registry = PluginBundleRegistry(configDir)
    assertThat(registry.registerIfAbsent(original)).isTrue()
    assertThat(registry.registerIfAbsent(updated)).isFalse()
    assertThat(registry[original.descriptor.id]!!.version).isEqualTo("1.0")

    assertThat(registry.replace(updated)).isTrue()
    val restored = PluginBundleRegistry(configDir)[updated.descriptor.id]!!
    assertThat(restored.version).isEqualTo("2.0")
    val installed = Files.newDirectoryStream(directory).use { it.single() }
    assertThat(Files.readAllBytes(installed)).isEqualTo(content)
  }

  @Test
  fun `concurrent registrations publish one record`() {
    val attempts = listOf(bundle(), bundle(version = "2.0"))
    val start = CyclicBarrier(attempts.size)
    val results = Executors.newFixedThreadPool(attempts.size).use { executor ->
      attempts.map { bundle ->
        executor.submit<Boolean> {
          start.await(5, SECONDS)
          PluginBundleRegistry(configDir).registerIfAbsent(bundle)
        }
      }.map { it.get(10, SECONDS) }
    }

    assertThat(results).containsExactlyInAnyOrder(true, false)
    val installed = PluginBundleRegistry(configDir).list().single()
    assertThat(installed.version).isEqualTo(attempts[results.indexOf(true)].descriptor.version)
  }

  @Test
  fun `lists valid records when a write is interrupted or a record is damaged`() {
    val readable = bundle()
    val damaged = bundle(id = PluginBundleId("ruby"))
    val registry = PluginBundleRegistry(configDir)
    assertThat(registry.registerIfAbsent(damaged)).isTrue()
    Files.newDirectoryStream(directory, "*.json").use { it.single() }.writeText("{")
    assertThat(registry.registerIfAbsent(readable)).isTrue()
    directory.resolve(".bundle-interrupted.tmp").writeText("{")

    val reopened = PluginBundleRegistry(configDir)
    assertThat(reopened.list().map { it.id }).containsExactly(readable.descriptor.id)
    assertThatThrownBy { reopened[damaged.descriptor.id] }.isInstanceOf(IOException::class.java)
    assertThat(reopened.registerIfAbsent(damaged)).isFalse()
  }

  private fun bundle(
    id: PluginBundleId = BUNDLE_ID,
    version: String = "1.0",
  ): PluginBundleDescriptorFile = PluginBundleDescriptorFile.read(bundleContent(id, version).inputStream())

  private fun bundleContent(id: PluginBundleId, version: String): ByteArray {
    val json = buildJsonObject {
      put("id", id.value)
      put("name", "Go")
      put("vendor", "JetBrains")
      put("version", version)
      put("description", "Go tools")
      put("until", "271.*")
      put("included", buildJsonArray { add(JsonPrimitive("example.go")) })
      put("icon", "data:image/png;base64,AA==")
      put("replaces", "GoLand")
      put("extension", true)
    }
    return "\r\n$json\r\n".toByteArray()
  }
}

private val BUNDLE_ID = PluginBundleId("go")
