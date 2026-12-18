// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.dist.JarSourceRecipe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The package ownership of the two halves: each half writes only its own packages, and the ultimate half reuses a
 * community target when its own text is equal.
 */
class DistOwnershipTest {
  @TempDir
  lateinit var dir: Path

  /** The community plugin of the synthetic index, in `@community//plugins/c`. */
  private val communityPlugin = "intellij.c"

  /** A half below the monorepo root that owns every package outside `community/`, as the ultimate half does. */
  private val monorepoHalf = object : DistHalf by CommunityDistHalf {
    override val name: String
      get() = "monorepo"

    override val rootDirectory: String
      get() = ""

    override fun ownsPackage(directory: String): Boolean = !isCommunityDirectory(directory)
  }

  @Test
  fun `each half writes only the packages of its own half`() {
    assertThat(monorepoHalf.ownsPackage("community/plugins/c")).isFalse()
    assertThat(monorepoHalf.ownsPackage("plugins/x")).isTrue()
    assertThat(monorepoHalf.ownsPackage(DIST_CONTENT_MODULE_JARS_PACKAGE)).isTrue()
    // The community half writes relative to its root, so every package it names is a community package.
    assertThat(CommunityDistHalf.ownsPackage("plugins/c")).isTrue()
    assertThat(CommunityDistHalf.ownsPackage("build/dist-descriptors/intellij.c")).isTrue()
  }

  @Test
  fun `a write outside the packages of the half fails and names the path`() {
    monorepoHalf.requireWritable("build/dist-descriptors/$communityPlugin/BUILD.bazel")
    assertThatThrownBy { monorepoHalf.requireWritable("community/plugins/c/intellij.c.dev-plan.json") }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("community/plugins/c/intellij.c.dev-plan.json")
      .hasMessageContaining("monorepo half")

    CommunityDistHalf.requireWritable("plugins/c/BUILD.bazel")
  }

  @Test
  fun `the ultimate half reuses an equal community section and moves a differing one into a product package`() {
    val own = mapOf("intellij.equal" to "dist_plugin(a)", "intellij.other" to "dist_plugin(b)", "intellij.unplanned" to "dist_plugin(c)")
    val upstream = mapOf("intellij.equal" to "dist_plugin(a)", "intellij.other" to "dist_plugin(x)")

    assertThat(divergentDevSections(plugins = own.keys, sections = own, otherSections = upstream))
      .containsExactly("intellij.other", "intellij.unplanned")
  }

  @Test
  fun `the ultimate half reuses an equal content_module_jar call and relocates a differing one`() {
    val index = syntheticIndex(dir, communityPlugin to "@community//plugins/c:c.jar", "intellij.x" to "//plugins/x:x.jar")
    val call = "content_module_jar(module = \":c\")\n"

    assertThat(isRelocatedContentModuleJarCall(communityPlugin, call, upstreamCalls = mapOf(communityPlugin to call), index = index)).isFalse()
    assertThat(isRelocatedContentModuleJarCall(communityPlugin, call, upstreamCalls = mapOf(communityPlugin to "other\n"), index = index)).isTrue()
    assertThat(isRelocatedContentModuleJarCall(communityPlugin, call, upstreamCalls = emptyMap(), index = index)).isTrue()
    // An ultimate module and a run without a community result relocate nothing.
    assertThat(isRelocatedContentModuleJarCall("intellij.x", call, upstreamCalls = emptyMap(), index = index)).isFalse()
    assertThat(isRelocatedContentModuleJarCall(communityPlugin, call, upstreamCalls = null, index = index)).isFalse()
  }

  @Test
  fun `a relocated call names the community module and its libraries in the ultimate spelling`() {
    val index = syntheticIndex(dir, communityPlugin to "@community//plugins/c:c.jar")
    val jar = ContentModuleJarTarget(
      libraryTargetLabels = listOf("//libraries/x", "@lib//:y"),
      modulesBefore = listOf("//platform/core"),
      modulesAfter = emptyList(),
      sources = listOf(JarSourceRecipe(input = communityPlugin, kind = "module", filter = "module-v1")),
    )

    val call = relocatedContentModuleJarCall(communityPlugin, jar, index)

    assertThat(call).startsWith("content_module_jar(\n    name = \"intellij.c_content_module_jar\",\n")
    assertThat(call).contains("module = \"@community//plugins/c:c\"")
    assertThat(call).contains("\"@community//libraries/x\"").contains("\"@lib//:y\"")
    assertThat(call).contains("modules_before = [\"@community//platform/core\"]")
    assertThat(relocatedContentModuleJarLabel(communityPlugin)).isEqualTo("//build/dist-content-module-jars:intellij.c_content_module_jar")
    assertThat(renderRelocatedContentModuleJarPackage(emptyMap(), monorepoHalf)).isNull()
    assertThat(renderRelocatedContentModuleJarPackage(mapOf(communityPlugin to call), monorepoHalf))
      .contains("load(\"@community//platform/build-scripts/bazel-rules:content_module_jar.bzl\", \"content_module_jar\")")
      .endsWith(call)
  }

  @Test
  fun `the ultimate half reuses the plan files and the calls of an equal complex community plugin`() {
    val plans = communityPlans(planText = "{\"library\": \"//libraries/x\"}\n", call = "dist_complex_plugin(descriptor = \"//plugins/c:intellij.c_dev_descriptor\")\n")
    val ultimateText = mapOf("intellij.c.dev-plan.json" to "{\"library\": \"@community//libraries/x\"}\n")
    val ultimateCall = "dist_complex_plugin(descriptor = \"@community//plugins/c:intellij.c_dev_descriptor\")\n"

    assertThat(plans.acceptsUpstreamPlans(communityPlugin, ultimateText, ultimateCall)).isTrue()
    val home = plans.upstreamHome(communityPlugin)
    assertThat(home.directory).isEqualTo("community/plugins/c")
    assertThat(home.packageLabel).isEqualTo("@community//plugins/c")
    assertThat(home.callIsCrossHalf).isFalse()

    assertThat(plans.acceptsUpstreamPlans(communityPlugin, mapOf("intellij.c.dev-plan.json" to "{}\n"), ultimateCall)).isFalse()
    assertThat(plans.acceptsUpstreamPlans(communityPlugin, ultimateText, ultimateCall.replace("_dev_descriptor", "_other"))).isFalse()
    assertThat(plans.acceptsUpstreamPlans(communityPlugin, ultimateText, crossHalfCalls = null)).isFalse()
    assertThat(plans.acceptsUpstreamPlans("intellij.unknown", ultimateText, ultimateCall)).isFalse()
  }

  @Test
  fun `the ultimate half keeps a complex plugin whose equal texts name a label outside the community call labels`() {
    val call = "dist_complex_plugin(libraries = {\"@jcef_{platform}//:files\": \"x\"})\n"
    val planText = "{\"input\": \"@ultimate_lib//:profiler\"}\n"
    val plans = communityPlans(planText = planText, call = call)

    assertThat(plans.acceptsUpstreamPlans(communityPlugin, mapOf("intellij.c.dev-plan.json" to planText), call)).isFalse()
    // A download repository that the community calls name is a community call label.
    assertThat(communityPlans(planText = "{}\n", call = call).acceptsUpstreamPlans(communityPlugin, mapOf("intellij.c.dev-plan.json" to "{}\n"), call)).isTrue()
  }

  @Test
  fun `one key with one product class in both registries is one community product, and the second half states only its additional tier`() {
    val ultimateClasses = mapOf("Idea" to "IdeaCommunityProperties", "AndroidStudio" to "AndroidStudioWithMarketplaceProperties", "idea" to "IdeaProperties")
    val communityClasses = mapOf("Idea" to "IdeaCommunityProperties", "AndroidStudio" to "AndroidStudioProperties")

    assertThat(distCommunityProducts(ultimateClasses, communityClasses)).containsExactly("Idea")
    // A key with two classes states two products.
    assertThat(distCommunityProducts(mapOf("AndroidStudio" to "AndroidStudioWithMarketplaceProperties"), communityClasses)).isEmpty()
    // A key that the community half does not plan is not a community product.
    assertThat(distCommunityProducts(ultimateClasses, emptyMap())).isEmpty()

    // The component map of a community product states only the additional tier.
    val components = mapOf(
      "Idea" to mapOf(
        DistPluginTier.BUNDLED to listOf(GeneratedPluginComponent("intellij.java.plugin", label = "//build/dist-descriptors/intellij.java.plugin:c")),
        DistPluginTier.ADDITIONAL to listOf(GeneratedPluginComponent("intellij.devkit", label = "//plugins/devkit:c")),
      ),
      "idea" to mapOf(
        DistPluginTier.BUNDLED to listOf(GeneratedPluginComponent("intellij.java.plugin", label = "//plugins/java:c")),
        DistPluginTier.ADDITIONAL to emptyList(),
      ),
    )
    val rendered = renderPluginComponents(components, planLabel = { it }, communityProducts = setOf("Idea")) { emptyList() }
    assertThat(rendered).isEqualTo(
      """
      # The component of each plugin in most products, keyed by main module.
      _LABELS = {
          "intellij.devkit": "//plugins/devkit:c",
          "intellij.java.plugin": "//plugins/java:c",
      }

      # The platform stem of each platform-specific plugin in most products, keyed by main module.
      _PLATFORM_STEMS = {
      }

      # The main modules of each tier, by product key. The bundled tier is in composition order.
      _PRODUCTS = {
          "Idea": {
              "additional": [
                  "intellij.devkit",
              ],
          },
          "idea": {
              "bundled": [
                  "intellij.java.plugin",
              ],
              "additional": [
              ],
          },
      }

      DIST_PLUGIN_COMPONENTS = plugin_components(
          labels = _LABELS,
          platform_stems = _PLATFORM_STEMS,
          products = _PRODUCTS,
      )

      """.trimIndent()
    )
  }

  @Test
  fun `the component map states the component of a plugin once and each component that differs in one product`() {
    fun stemLabels(stem: String) = HOST_PLATFORMS.associateWith { "${stem}_${it}_component" }
    val windows = mapOf("windows_aarch64" to "//w:w_windows_aarch64_component", "windows_x64" to "//w:w_windows_x64_component")
    val components = mapOf(
      "a" to mapOf(
        DistPluginTier.BUNDLED to listOf(GeneratedPluginComponent("p", labels = stemLabels("//p:p")), GeneratedPluginComponent("j", label = "//j:c")),
        DistPluginTier.ADDITIONAL to listOf(GeneratedPluginComponent("w", labels = windows)),
      ),
      "b" to mapOf(
        DistPluginTier.BUNDLED to listOf(GeneratedPluginComponent("j", label = "//j:c"), GeneratedPluginComponent("p", label = "//p:p.B_component")),
        DistPluginTier.ADDITIONAL to emptyList(),
      ),
      "c" to mapOf(
        DistPluginTier.BUNDLED to listOf(GeneratedPluginComponent("p", labels = stemLabels("//p:p")), GeneratedPluginComponent("j", labels = stemLabels("//j:j.C"))),
        DistPluginTier.ADDITIONAL to emptyList(),
      ),
    )
    val rendered = renderPluginComponents(components, planLabel = { it }, communityProducts = emptySet()) { emptyList() }

    assertThat(rendered).contains(
      """
      _LABELS = {
          "j": "//j:c",
          "w": {
              "windows_aarch64": "//w:w_windows_aarch64_component",
              "windows_x64": "//w:w_windows_x64_component",
          },
      }

      # The platform stem of each platform-specific plugin in most products, keyed by main module.
      _PLATFORM_STEMS = {
          "p": "//p:p",
      }
      """.trimIndent(),
      """
      _PRODUCT_LABELS = {
          "b": {
              "p": "//p:p.B_component",
          },
      }
      """.trimIndent(),
      """
      _PRODUCT_PLATFORM_STEMS = {
          "c": {
              "j": "//j:j.C",
          },
      }
      """.trimIndent(),
      """
          product_labels = _PRODUCT_LABELS,
          product_platform_stems = _PRODUCT_PLATFORM_STEMS,
      )
      """.trimIndent(),
    )
  }

  @Test
  fun `each half states the refusals of every stated mode`() {
    val community = listOf("Idea" to "monolith", "AndroidStudio" to "monolith")

    assertThat(distRefusingModeIds(community)).containsExactly("frontend")
    assertThat(distRefusingModeIds(community + ("Client" to "frontend"))).containsExactly("frontend")
    assertThatThrownBy { distRefusingModeIds(listOf("Server" to "backend")) }
      .hasMessageContaining("[Server]")
      .hasMessageContaining("backend")
  }

  @Test
  fun `a resource statement that the community half does not declare is reported with its layout`() {
    val ultimate = DistResourceStatements()
    ultimate.addDirectory("@community//python", "helpers/pydev", requester = "intellij.python")
    ultimate.addDirectory("@community//python", "helpers/common", requester = "intellij.python")
    val community = DistResourceStatements()
    community.addDirectory("//python", "helpers/common")

    assertThat(ultimate.missingIn(community, "@community//python")).containsExactly("directory helpers/pydev")
    assertThat(ultimate.requesters("@community//python")).containsExactly("intellij.python")
    community.addDirectory("//python", "helpers/pydev")
    assertThat(ultimate.missingIn(community, "@community//python")).isEmpty()
  }

  @Test
  fun `the same set of foreign plugins passes the fixpoint check and a changed set names the difference`() {
    assertThatCode { requireForeignFixpoint(foreign = setOf("intellij.a", "intellij.b"), second = setOf("intellij.b", "intellij.a")) }
      .doesNotThrowAnyException()
    assertThatThrownBy { requireForeignFixpoint(foreign = setOf("intellij.a", "intellij.b"), second = setOf("intellij.c", "intellij.a")) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("The second computation of the ultimate half changes the foreign community plugins. It adds [intellij.c] and removes [intellij.b].")
  }

  /** The plans of a community half whose own package of [communityPlugin] holds one plan file and one call. */
  private fun communityPlans(planText: String, call: String): DistOwnPackagePlans {
    return DistOwnPackagePlans(
      homes = mapOf(communityPlugin to DistPluginPlanHome("plugins/c", "@community//plugins/c", callIsCrossHalf = false, exportsPlanFiles = false)),
      planFiles = mapOf(communityPlugin to mapOf("intellij.c.dev-plan.json" to planText)),
      sectionCalls = mapOf(communityPlugin to call),
      rootDirectory = "community",
    )
  }
}
