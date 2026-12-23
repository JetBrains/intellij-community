// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * An edit of one plugin or of one value changes only its own lines of a generated file. So two independent edits merge,
 * and the merged file is the file that the generator writes for both edits.
 */
class DistGeneratedDiffLocalityTest {
  private val products = (1..12).associate { product ->
    "P${product.toString().padStart(2, '0')}" to (1..60).filter { it <= 45 || it % product == 0 }.map(::plugin)
  }

  private fun plugin(number: Int): String = "intellij.p${number.toString().padStart(2, '0')}"

  @Test
  fun `a new plugin changes the call of no other plugin`() {
    val base = render(products)
    val changed = render(withPlugin("intellij.p20a", products.keys))

    assertThat(changed - "intellij.p20a").isEqualTo(base)
    assertThat(changed.getValue("intellij.p20a")).contains("bundled = [\"ALL\"]")
  }

  @Test
  fun `two independent plugins give the calls of both`() {
    val base = render(products)
    val first = render(withPlugin("intellij.p10a", products.keys)) - base.keys
    val second = render(withPlugin("intellij.p30a", setOf("P03", "P07"))) - base.keys

    val both = withPlugin("intellij.p30a", setOf("P03", "P07"), withPlugin("intellij.p10a", products.keys))
    assertThat(render(both)).isEqualTo(base + first + second)
  }

  @Test
  fun `a new product of a group changes only the calls of its plugins that the group does not cover`() {
    val base = render(products)
    val changed = render(products + ("P13" to (1..44).map(::plugin)), groups = mapOf("ALL" to products.keys + "P13"))

    assertThat(changed.filter { (plugin, call) -> base.get(plugin) != call }.keys).isEqualTo(setOf(plugin(45)))
  }

  @Test
  fun `a new value renames no shared value`() {
    val base = listOf("_B" to "b", "_B" to "b", "_C" to "c", "_C" to "c")

    assertThat(sharedValuesByName(base) { it }).isEqualTo(mapOf("_B" to "b", "_C" to "c"))
    assertThat(sharedValuesByName(listOf("_A" to "a", "_A" to "a", "_B" to "x") + base) { it })
      .isEqualTo(mapOf("_A" to "a", "_B" to "b", "_C" to "c"))
    assertThat(sharedValuesByName(listOf("_A" to "2", "_A" to "1", "_A" to "2", "_A" to "1")) { it }).isEqualTo(mapOf("_A" to "1"))
    assertThat(sharedValuesByName(listOf("_A" to "1", "_A" to "2")) { it }).isEmpty()
  }

  private fun withPlugin(plugin: String, owners: Set<String>, base: Map<String, List<String>> = products): Map<String, List<String>> {
    return base.mapValues { (product, plugins) -> if (product in owners) plugins + plugin else plugins }
  }

  private fun render(products: Map<String, List<String>>, groups: Map<String, Set<String>> = mapOf("ALL" to this.products.keys)): Map<String, String> {
    val components = products.mapValues { (_, plugins) ->
      mapOf(
        DistPluginTier.BUNDLED to plugins.map { GeneratedPluginComponent(it, label = "//plugins/$it:c") },
        DistPluginTier.ADDITIONAL to emptyList(),
      )
    }
    return renderPluginProducts(
      components = components,
      communityProducts = emptySet(),
      groups = groups,
      testPlugins = emptyMap(),
      updatePlugins = emptyMap(),
      callPackage = { "//plugins/$it" },
      pluginPackage = { "//plugins/$it" },
      planLabel = { it },
    )
  }
}
