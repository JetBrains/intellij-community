// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.dev

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.dist.NATIVE_TREE_INPUT_PREFIX
import org.jetbrains.intellij.build.dist.PluginPackingAsset
import org.jetbrains.intellij.build.dist.PluginPackingProjection
import org.jetbrains.intellij.build.dist.planPluginPacking
import org.junit.jupiter.api.Test

internal class DevPluginNativeTreeAssetTest {
  private val jar = PluginPackingAsset(destination = "lib/modules/intellij.libraries.jna.jar", inputs = listOf("module:intellij.libraries.jna"))
  private val nativeTree = PluginPackingAsset(
    destination = "lib/jna",
    inputs = listOf(NATIVE_TREE_INPUT_PREFIX + "intellij.libraries.jna"),
    kind = "tree",
    classPath = false,
  )

  @Test
  fun `native tree is planned next to its jar`() {
    val assets = listOf(jar, nativeTree)

    val plan = planPluginPacking(
      plugin = "intellij.jna.plugin",
      variant = "linux_x64",
      assets = assets,
      operations = emptyList(),
      preparationRoots = emptyList(),
      artifacts = emptyList(),
    )
    assertThat(plan.assets.map { it.asset.destination }).containsExactly("lib/modules/intellij.libraries.jna.jar", "lib/jna")
  }

  @Test
  fun `plan file asset with a scope is refused`() {
    val text = """
      {"plugin": "intellij.jna.plugin", "variant": "linux_x64", "assets": [
        {"destination": "lib/jna", "inputs": ["native-tree:intellij.libraries.jna"], "kind": "tree", "classPath": false, "scope": "distribution"}
      ]}
    """.trimIndent()

    assertThatThrownBy { Json.decodeFromString(PluginPackingProjection.serializer(), text) }
      .isInstanceOf(SerializationException::class.java)
      .hasMessageContaining("scope")
  }
}
