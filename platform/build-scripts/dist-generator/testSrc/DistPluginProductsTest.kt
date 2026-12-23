// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The `dist_plugin_products` call of a plugin, see [renderPluginProducts]. */
class DistPluginProductsTest {
  private val groups = mapOf("ALL" to setOf("a", "b", "c"), "PAIR" to setOf("a", "b"))

  private fun component(module: String, label: String = "//plugins/$module:c"): GeneratedPluginComponent = GeneratedPluginComponent(module, label = label)

  private fun ijPlugin(module: String): GeneratedPluginComponent {
    return GeneratedPluginComponent(module, label = "//plugins/$module:${module}_plugin", ijPlugin = true)
  }

  private fun platformComponent(module: String, stem: String, platforms: Collection<String> = HOST_PLATFORMS): GeneratedPluginComponent {
    return GeneratedPluginComponent(module, labels = platforms.associateWith { "${stem}_${it}_component" })
  }

  private fun tiers(
    bundled: List<GeneratedPluginComponent> = emptyList(),
    additional: List<GeneratedPluginComponent> = emptyList(),
  ): Map<DistPluginTier, List<GeneratedPluginComponent>> {
    return mapOf(DistPluginTier.BUNDLED to bundled, DistPluginTier.ADDITIONAL to additional)
  }

  private fun render(
    components: Map<String, Map<DistPluginTier, List<GeneratedPluginComponent>>>,
    communityProducts: Set<String> = emptySet(),
    testPlugins: Map<String, List<String>> = emptyMap(),
    updatePlugins: Map<String, List<String>> = emptyMap(),
    callPackage: (String) -> String = { "//plugins/$it" },
  ): Map<String, String> {
    return renderPluginProducts(
      components = components,
      communityProducts = communityProducts,
      groups = groups,
      testPlugins = testPlugins,
      updatePlugins = updatePlugins,
      callPackage = callPackage,
      pluginPackage = { "//plugins/$it" },
      planLabel = { it },
    )
  }

  @Test
  fun `a call names the groups and the products, and states no component for an ij_plugin target`() {
    val calls = render(mapOf(
      "a" to tiers(bundled = listOf(ijPlugin("p"))),
      "b" to tiers(bundled = listOf(ijPlugin("p"))),
      "c" to tiers(additional = listOf(ijPlugin("p"))),
    ))

    assertThat(calls).isEqualTo(mapOf("p" to """
      dist_plugin_products(
          name = "p",
          additional = ["c"],
          bundled = ["PAIR"],
      )

    """.trimIndent()))
  }

  @Test
  fun `the component of the most products is the component of the plugin, and each other one is a product component`() {
    val calls = render(mapOf(
      "a" to tiers(bundled = listOf(platformComponent("p", "//plugins/p:p"))),
      "b" to tiers(bundled = listOf(component("p", "//other:p.B_component"))),
      "c" to tiers(bundled = listOf(platformComponent("p", "//plugins/p:p"))),
    ))

    assertThat(calls.getValue("p")).isEqualTo("""
      dist_plugin_products(
          name = "p",
          bundled = ["ALL"],
          component = ":p_{platform}_component",
          product_components = {
              "b": "//other:p.B_component",
          },
      )

    """.trimIndent())
  }

  @Test
  fun `a plugin for some host platforms names them`() {
    val windows = listOf("windows_x64", "windows_aarch64")
    val calls = render(mapOf("a" to tiers(additional = listOf(platformComponent("w", "//plugins/w:w", windows)))))

    assertThat(calls.getValue("w")).contains("    platforms = [\n        \"windows_aarch64\",\n        \"windows_x64\",\n    ],\n")
  }

  @Test
  fun `a call in another package names the package of the plugin`() {
    val calls = render(mapOf("a" to tiers(bundled = listOf(ijPlugin("p"), component("q"))))) { "//community-plugins" }

    assertThat(calls.getValue("p")).contains("    package = \"//plugins/p\",\n").doesNotContain("component")
    assertThat(calls.getValue("q")).contains("    component = \"//plugins/q:c\",\n").doesNotContain("package")
  }

  @Test
  fun `a community product states only its additional tier`() {
    val calls = render(
      mapOf("a" to tiers(bundled = listOf(component("p")), additional = listOf(component("q"))), "b" to tiers(bundled = listOf(component("p")))),
      communityProducts = setOf("a"),
    )

    assertThat(calls.getValue("p")).contains("    bundled = [\"b\"],\n")
    assertThat(calls.getValue("q")).contains("    additional = [\"a\"],\n")
  }

  @Test
  fun `a call names the products that do not update the plugin, and a test plugin needs no such name`() {
    val components = mapOf(
      "a" to tiers(additional = listOf(component("p"), component("q"), component("t"))),
      "b" to tiers(additional = listOf(component("p"), component("t"))),
    )
    val calls = render(components, testPlugins = mapOf("a" to listOf("t"), "b" to listOf("t")), updatePlugins = mapOf("a" to listOf("q")))

    assertThat(calls.getValue("p")).contains("    not_updated = [\"a\"],\n")
    assertThat(calls.getValue("q")).doesNotContain("not_updated")
    assertThat(calls.getValue("t")).contains("    test = True,\n").doesNotContain("not_updated")

    assertThatThrownBy { render(components, updatePlugins = mapOf("a" to listOf("missing"))) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("[missing] of 'a'")
  }

  @Test
  fun `the generator needs the mark of each plugin module in the generated file list`(@TempDir root: Path) {
    val file = Files.createDirectories(root.resolve("build")).resolve("bazel-generated-file-list.txt")
    Files.writeString(file, "plugins/a intellij.a intellij.b*\n")

    checkPluginModulesAreListed(root, listOf("intellij.b"))
    assertThatThrownBy { checkPluginModulesAreListed(root, listOf("intellij.a", "intellij.b")) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("[intellij.a]")
  }
}
