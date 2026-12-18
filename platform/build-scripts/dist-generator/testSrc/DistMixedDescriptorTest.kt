// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicArtifact
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicArtifactCatalogue
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicVariant
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.dev.DevPluginPreparationRecipe
import org.jetbrains.intellij.build.dist.CanonicalJarRecipe
import org.jetbrains.intellij.build.dist.JarSourceRecipe
import org.jetbrains.intellij.build.dist.JarWriterRecipe
import org.jetbrains.intellij.build.dist.PluginPackingAsset
import org.jetbrains.intellij.build.dist.PluginPackingProjection
import org.jetbrains.intellij.build.dist.ReusableJarArtifact
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.jps.model.JpsElementFactory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.TreeMap

/**
 * A plugin that one product plans as a neutral descriptor variant (`""`) and another product plans only as per-platform
 * variants keeps `""` in `dist_plugin(..., variants = [...])` and binds without failing baseline checks.
 */
class DistMixedDescriptorTest {
  @TempDir
  lateinit var dir: Path

  private val plugin = "intellij.c"
  private val moduleTarget = "@community//plugins/c:c"
  private val platforms = listOf("darwin_aarch64", "linux_x64")

  @Test
  fun `a section emits variants with the neutral token when neutral and per-platform leaves coexist`() {
    val index = syntheticIndex(dir, plugin to "$moduleTarget.jar")
    val mixedDraft = pendingSection(
      index = index,
      variants = listOf("") + platforms,
    )
    val mixedBody = mixedDraft.render(packaging = null).body

    assertThat(mixedBody).contains(
      "    variants = [\n" +
      "        \"\",\n" +
      "        \"darwin_aarch64\",\n" +
      "        \"linux_x64\",\n" +
      "    ],\n",
    )

    val platformOnlyDraft = pendingSection(
      index = index,
      variants = platforms,
    )
    val platformOnlyBody = platformOnlyDraft.render(packaging = null).body

    assertThat(platformOnlyBody).contains(
      "    variants = [\n" +
      "        \"darwin_aarch64\",\n" +
      "        \"linux_x64\",\n" +
      "    ],\n",
    )
  }

  @Test
  fun `a section omits variants when only the neutral descriptor leaf exists`() {
    val index = syntheticIndex(dir, plugin to "$moduleTarget.jar")
    val neutralDraft = pendingSection(
      index = index,
      variants = listOf(""),
    )

    val body = neutralDraft.render(packaging = null).body

    assertThat(body).contains("    main_module = \"$plugin\",\n")
    assertThat(body).doesNotContain("variants")
  }

  @Test
  fun `bindPluginPlanEntries binds a plugin with neutral and per-platform products in any product order`() {
    val index = syntheticIndex(dir, plugin to "$moduleTarget.jar")
    val layout = PluginLayout.pluginAuto(plugin) {}
    val descriptorPlans = listOf(
      PluginDescriptorPlan(
        platformPrefix = "bundled",
        plugins = listOf(descriptorEntry(layout = layout, variant = "")),
      ),
      PluginDescriptorPlan(
        platformPrefix = "perPlatform",
        plugins = platforms.map { variant -> descriptorEntry(layout = layout, variant = variant) },
      ),
    )

    for (productOrder in listOf(listOf("perPlatform", "bundled"), listOf("bundled", "perPlatform"))) {
      val half = object : DistHalf by CommunityDistHalf {
        override val splitDistributions: Map<String, SplitDistribution> = productOrder.associateWithTo(LinkedHashMap()) { SplitDistribution() }
      }
      val residueClasses = computeDescriptorResidueClasses(descriptorPlans, productOrder = productOrder)
      val neutralClasses = residueClasses.getValue(plugin)
      assertThat(neutralClasses.plans("bundled")).isTrue()
      assertThat(neutralClasses.isBaseline("bundled")).isTrue()
      assertThat(neutralClasses.plans("perPlatform")).isFalse()
      assertThatThrownBy { neutralClasses.isBaseline("perPlatform") }
        .isInstanceOf(IllegalStateException::class.java)
        .hasMessageContaining("does not plan")

      val allVariants = listOf("") + platforms
      val draft = pendingSection(index = index, variants = allVariants)
      val verdicts = DistToolVerdicts(
        contentModuleJarLabels = emptyMap(),
        pluginRecords = mapOf(plugin to draft.record),
        population = setOf(plugin),
      )
      val crossHalfPackages = collectCrossHalfDescriptorPackages(
        verdicts = verdicts,
        classes = residueClasses,
        planLabel = index::planLabel,
        conventionalLabel = index::conventionalDescriptorLabel,
        half = half,
      )
      val sections = DistBuildSections.create(
        pendingSections = mapOf(plugin to draft),
        verdicts = verdicts,
        descriptorPlans = descriptorPlans,
        residueClasses = residueClasses,
        crossHalfDescriptorPackages = crossHalfPackages,
        index = index,
        half = half,
      )

      val bundledEntry = planEntry(index = index, product = "bundled", layout = layout, variants = listOf(""))
      val perPlatformEntry = planEntry(index = index, product = "perPlatform", layout = layout, variants = platforms)
      for (entry in listOf(perPlatformEntry, bundledEntry)) {
        for ((variant, record) in entry.records) {
          sections.registerPluginPlan(entry.key(variant), record)
        }
      }

      sections.bindPluginPlanEntries(listOf(perPlatformEntry, bundledEntry))

      assertThat(sections.pluginPlanEntries.map { it.product to it.records.keys }).containsExactlyInAnyOrder(
        "bundled" to setOf(""),
        "perPlatform" to platforms.toSet(),
      )
      assertThat(sections.simplePackaging(plugin)).isNull()
      assertThat(sections.devSections.getValue(plugin)).contains(
        "    variants = [\n" +
        "        \"\",\n" +
        "        \"darwin_aarch64\",\n" +
        "        \"linux_x64\",\n" +
        "    ],\n",
      )
    }
  }

  private fun pendingSection(index: DistBazelIndex, variants: List<String>): PendingDevSection {
    val context = DevSectionContext(
      mainModule = plugin,
      isCommunity = true,
      index = index,
      outputProvider = SourceRootModuleOutputProvider(JpsElementFactory.getInstance().createModel().project),
      warn = {},
    )
    val descriptorTargets = variants.associateWithTo(TreeMap()) { variant ->
      "@community//plugins/c:${index.pluginDescriptorTargetName(plugin, variant)}"
    }
    return PendingDevSection(
      context = context,
      content = null,
      descriptors = variants.map(::descriptorLeaf),
      record = DevSectionRecord(descriptorTargets = descriptorTargets),
      loadStatements = emptyList(),
    )
  }

  private fun descriptorLeaf(variant: String): PluginDescriptorLeaf = PluginDescriptorLeaf(
    variant = variant,
    descriptor = "resources/META-INF/plugin.xml",
    descriptors = emptyMap(),
    libraryDescriptors = emptyMap(),
    refusedContentModules = emptyList(),
    modeRefusedContentModules = emptyMap(),
    separateJar = emptyList(),
    markers = emptyList(),
    versionSuffix = "",
    compatibleBuildRange = null,
    directoryName = "",
    embedContentModules = true,
    exactVersion = false,
    retainProductDescriptor = false,
    embeddedProductDescriptor = null,
  )

  private fun descriptorEntry(layout: PluginLayout, variant: String): PluginDescriptorEntry {
    return PluginDescriptorEntry(
      mainModule = layout.mainModule,
      variant = variant,
      moduleTarget = moduleTarget,
      descriptor = "resources/META-INF/plugin.xml",
      refusedContentModules = emptyList(),
      separateJar = emptyList(),
      descriptors = emptyList(),
      includeDescriptors = emptyList(),
      libraryDescriptorRows = emptyList(),
      libraryDescriptors = emptyList(),
      markers = emptyList(),
      versionSuffix = "",
      compatibleBuildRange = null,
      derivesOsArchStamps = false,
      embedsContentModules = true,
      exactVersion = false,
      retainProductDescriptor = false,
      directoryName = null,
      layout = layout,
      published = false,
    )
  }

  private fun planEntry(index: DistBazelIndex, product: String, layout: PluginLayout, variants: List<String>): DistPluginPlanEntry {
    val layouts = LinkedHashMap<String, PluginLayout>()
    val records = LinkedHashMap<String, DistPluginPlanRecord>()
    for (variant in variants) {
      layouts.put(variant, layout)
      records.put(variant, planRecord(index = index, variant = variant))
    }
    return DistPluginPlanEntry(
      product = product,
      tier = DistPluginTier.BUNDLED,
      mainModule = plugin,
      layouts = layouts,
      records = records,
    )
  }

  private fun planRecord(index: DistBazelIndex, variant: String): DistPluginPlanRecord {
    val descriptor = distDescriptorInputId(plugin)
    val descriptorLabel = "@community//plugins/c:${index.pluginDescriptorTargetName(plugin, variant)}"
    val recipe = CanonicalJarRecipe(
      sources = listOf(
        JarSourceRecipe(descriptor, "file", "none", PLUGIN_XML_RELATIVE_PATH, options = listOf("patch")),
        JarSourceRecipe(plugin, "module", "module-v1"),
      ),
      writer = JarWriterRecipe(mergeEntities = true),
    )
    val mainJar = PluginPackingAsset(destination = "lib/c.jar", inputs = listOf(descriptor, plugin), recipe = recipe)
    val plan = object : DistPluginBuildPlan {
      override val projection = PluginPackingProjection(plugin = plugin, variant = variant, assets = listOf(mainJar))
      override val catalogue = PluginSymbolicArtifactCatalogue(
        artifacts = listOf(
          PluginSymbolicArtifact(id = descriptor, kind = "file", fileName = "plugin.xml"),
          PluginSymbolicArtifact(id = plugin, kind = "directory", fileName = plugin),
        ),
        moduleRoots = mapOf(plugin to listOf(plugin)),
        libraries = emptyList(),
      )
      override val requiredRawInputs = listOf(
        DistPluginRawInput(id = descriptor, label = descriptorLabel, kind = "file", fileName = "plugin.xml"),
        DistPluginRawInput(id = plugin, label = moduleTarget, kind = "directory", fileName = plugin),
      )
      override val requiredLibraries = emptyList<String>()
      override val reusableArtifacts = emptyList<ReusableJarArtifact>()
    }
    return DistPluginPlanRecord(
      variant = PluginSymbolicVariant(id = variant),
      plan = plan,
      preparationRecipe = DevPluginPreparationRecipe(operations = emptyList()),
    )
  }
}
