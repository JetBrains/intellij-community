// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicArtifact
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicArtifactCatalogue
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicVariant
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.dev.DevPluginPreparationOperation
import org.jetbrains.intellij.build.dev.DevPluginReference
import org.jetbrains.intellij.build.dev.LayoutAsset
import org.jetbrains.intellij.build.dev.LayoutAssetPreparation
import org.jetbrains.intellij.build.dev.LayoutAssetTransform
import org.jetbrains.intellij.build.dist.CanonicalJarRecipe
import org.jetbrains.intellij.build.dist.JarSourceRecipe
import org.jetbrains.intellij.build.dist.JarWriterRecipe
import org.jetbrains.intellij.build.dist.PluginPackingAsset
import org.jetbrains.intellij.build.dist.PluginPackingProjection
import org.jetbrains.intellij.build.dist.ReusableJarArtifact
import org.jetbrains.intellij.build.impl.PluginLayout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Tests for [renderDistPluginExecutionTargets], including archive-tree splitting when a `layout-assets` operation mixes
 * regular files and `archive-tree` entries under a shared parent directory.
 */
class DistPluginExecutionTargetsTest {
  @TempDir
  lateinit var dir: Path

  private val plugin = "intellij.x"
  private val moduleTarget = "//plugins/x:x"
  private val descriptorLabel = "//plugins/x:${plugin}_dev_descriptor"

  @Test
  fun `mixed layout-assets splits archive-tree entries by child destination to avoid file overlap`() {
    val op = DevPluginPreparationOperation(
      id = "op:native",
      kind = "layout-assets",
      inputs = listOf(
        DevPluginReference(artifact = "bin-linux"),
        DevPluginReference(artifact = "rules-clint"),
        DevPluginReference(artifact = "rules-pqc"),
      ),
      output = "native-tree",
      manifest = "keep",
      layoutAssets = LayoutAssetPreparation(
        format = "tree",
        assets = listOf(
          LayoutAsset(destination = "opengrep_linux", sources = listOf(0), mode = 493),
          LayoutAsset(destination = "rules", sources = listOf(1), transform = LayoutAssetTransform.archiveTree()),
          LayoutAsset(destination = "rules-pqc", sources = listOf(2), transform = LayoutAssetTransform.archiveTree()),
        ),
      ),
    )

    val variant = renderVariant(
      operations = listOf(op),
      rawInputs = listOf(
        DistPluginRawInput(id = "bin-linux", label = "@opengrep_linux//:files", kind = "file", fileName = "opengrep_linux"),
        DistPluginRawInput(id = "rules-clint", label = "@opengrep_rules_clint//:files", kind = "file", fileName = "rules.tar.gz"),
        DistPluginRawInput(id = "rules-pqc", label = "@opengrep_rules_pqc//:files", kind = "file", fileName = "rules-pqc.tar.gz"),
      ),
    )

    assertThat(variant.filesExpr).contains("\"lib/opengrep-native/opengrep_linux\": \"@opengrep_linux//:files\"")
    assertThat(variant.archiveTreesExpr).isEqualTo(
      "[\n" +
      "        \"{\\\"destination\\\":\\\"lib/opengrep-native/rules\\\",\\\"items\\\":[{\\\"target\\\":\\\"@opengrep_rules_clint//:files\\\"}]}\",\n" +
      "        \"{\\\"destination\\\":\\\"lib/opengrep-native/rules-pqc\\\",\\\"items\\\":[{\\\"target\\\":\\\"@opengrep_rules_pqc//:files\\\"}]}\",\n" +
      "    ]",
    )
    assertThat(variant.extraFileTargetsExpr)
      .contains("\"@opengrep_linux//:files\": \"@opengrep_linux//:files\"")
      .contains("\"@opengrep_rules_clint//:files\": \"@opengrep_rules_clint//:files\"")
      .contains("\"@opengrep_rules_pqc//:files\": \"@opengrep_rules_pqc//:files\"")
  }

  @Test
  fun `pure archive-tree layout-assets keeps one archive tree at the parent destination`() {
    val op = DevPluginPreparationOperation(
      id = "op:rules",
      kind = "layout-assets",
      inputs = listOf(
        DevPluginReference(artifact = "rules-clint"),
        DevPluginReference(artifact = "rules-pqc"),
      ),
      output = "native-tree",
      manifest = "keep",
      layoutAssets = LayoutAssetPreparation(
        format = "tree",
        assets = listOf(
          LayoutAsset(destination = "rules", sources = listOf(0), transform = LayoutAssetTransform.archiveTree()),
          LayoutAsset(destination = "rules-pqc", sources = listOf(1), transform = LayoutAssetTransform.archiveTree()),
        ),
      ),
    )

    val variant = renderVariant(
      operations = listOf(op),
      rawInputs = listOf(
        DistPluginRawInput(id = "rules-clint", label = "@opengrep_rules_clint//:files", kind = "file", fileName = "rules.tar.gz"),
        DistPluginRawInput(id = "rules-pqc", label = "@opengrep_rules_pqc//:files", kind = "file", fileName = "rules-pqc.tar.gz"),
      ),
    )

    assertThat(variant.filesExpr).isEqualTo("{}")
    assertThat(variant.archiveTreesExpr).isEqualTo(
      "[\"{\\\"destination\\\":\\\"lib/opengrep-native\\\",\\\"items\\\":[{\\\"target\\\":\\\"@opengrep_rules_clint//:files\\\",\\\"destination\\\":\\\"rules\\\"},{\\\"target\\\":\\\"@opengrep_rules_pqc//:files\\\",\\\"destination\\\":\\\"rules-pqc\\\"}]}\"]",
    )
  }

  @Test
  fun `a source tree below the parent destination splits archive-tree entries by child destination`() {
    val op = DevPluginPreparationOperation(
      id = "op:rules",
      kind = "layout-assets",
      inputs = listOf(
        DevPluginReference(artifact = "rules-clint"),
        DevPluginReference(artifact = "rules-pqc"),
        DevPluginReference(artifact = "rules-extra"),
      ),
      output = "native-tree",
      manifest = "keep",
      layoutAssets = LayoutAssetPreparation(
        format = "tree",
        assets = listOf(
          LayoutAsset(destination = "rules", sources = listOf(0), transform = LayoutAssetTransform.archiveTree()),
          LayoutAsset(destination = "rules-pqc", sources = listOf(1), transform = LayoutAssetTransform.archiveTree()),
          LayoutAsset(destination = "rules", sources = listOf(2), transform = LayoutAssetTransform.archiveTree()),
        ),
      ),
    )

    val variant = renderVariant(
      operations = listOf(op),
      rawInputs = listOf(
        DistPluginRawInput(id = "rules-clint", label = "@opengrep_rules_clint//:files", kind = "file", fileName = "rules.tar.gz"),
        DistPluginRawInput(id = "rules-pqc", label = "@opengrep_rules_pqc//:files", kind = "file", fileName = "rules-pqc.tar.gz"),
        DistPluginRawInput(id = "rules-extra", label = "@opengrep_rules_extra//:files", kind = "file", fileName = "rules-extra.tar.gz"),
        DistPluginRawInput(id = "helpers", label = "//plugins/x:helpers", kind = "directory", fileName = "helpers"),
      ),
      extraAssets = listOf(
        PluginPackingAsset(destination = "lib/opengrep-native/helpers", inputs = listOf("helpers"), kind = "tree", classPath = false),
      ),
    )

    assertThat(variant.archiveTreesExpr).isEqualTo(
      "[\n" +
      "        \"{\\\"destination\\\":\\\"lib/opengrep-native/rules\\\",\\\"items\\\":[{\\\"target\\\":\\\"@opengrep_rules_clint//:files\\\"},{\\\"target\\\":\\\"@opengrep_rules_extra//:files\\\"}]}\",\n" +
      "        \"{\\\"destination\\\":\\\"lib/opengrep-native/rules-pqc\\\",\\\"items\\\":[{\\\"target\\\":\\\"@opengrep_rules_pqc//:files\\\"}]}\",\n" +
      "    ]",
    )
  }

  private fun renderVariant(
    operations: List<DevPluginPreparationOperation>,
    rawInputs: List<DistPluginRawInput>,
    extraAssets: List<PluginPackingAsset> = emptyList(),
  ): DistPluginExecutionVariant {
    val index = syntheticIndex(dir, plugin to "$moduleTarget.jar")
    val descriptorId = distDescriptorInputId(plugin)
    val mainJar = PluginPackingAsset(
      destination = "lib/x.jar",
      inputs = listOf(descriptorId, plugin),
      recipe = CanonicalJarRecipe(
        sources = listOf(
          JarSourceRecipe(descriptorId, "file", "none", PLUGIN_XML_RELATIVE_PATH, options = listOf("patch")),
          JarSourceRecipe(plugin, "module", "module-v1"),
        ),
        writer = JarWriterRecipe(mergeEntities = true),
      ),
    )
    val treeAsset = PluginPackingAsset(
      destination = "lib/opengrep-native",
      inputs = listOf("native-tree"),
      kind = "tree",
      classPath = false,
    )
    val plan = object : DistPluginBuildPlan {
      override val projection = PluginPackingProjection(
        plugin = plugin,
        variant = "",
        assets = listOf(mainJar, treeAsset) + extraAssets,
        operations = operations,
      )
      override val catalogue = PluginSymbolicArtifactCatalogue(
        artifacts = listOf(PluginSymbolicArtifact(id = plugin, kind = "directory", fileName = plugin)),
        moduleRoots = mapOf(plugin to listOf(plugin)),
        libraries = emptyList(),
        testModules = emptySet(),
      )
      override val requiredRawInputs = listOf(
        DistPluginRawInput(id = plugin, label = moduleTarget, kind = "directory", fileName = plugin),
        DistPluginRawInput(id = descriptorId, label = descriptorLabel, kind = "file", fileName = "plugin.xml"),
      ) + rawInputs
      override val requiredLibraries = emptyList<String>()
      override val reusableArtifacts = emptyList<ReusableJarArtifact>()
    }
    val layout = PluginLayout.plugin(plugin)
    val record = DistPluginPlanRecord(
      variant = PluginSymbolicVariant(id = ""),
      plan = plan,
      originalLayout = DistPluginOriginalLayout(layout),
    )
    val entry = DistPluginPlanEntry(
      product = "idea",
      tier = DistPluginTier.BUNDLED,
      mainModule = plugin,
      layouts = mapOf("" to layout),
      records = mapOf("" to record),
    )
    val sections = DistBuildSections.create(
      pendingSections = emptyMap(),
      verdicts = DistToolVerdicts(contentModuleJarLabels = emptyMap(), pluginRecords = emptyMap(), population = emptySet()),
      descriptorPlans = emptyList(),
      residueClasses = emptyMap(),
      crossHalfDescriptorPackages = CrossHalfDescriptorPackages(
        planLabel = index::planLabel,
        half = CommunityDistHalf,
        descriptorTargets = emptyMap(),
        shared = emptyMap(),
        perProduct = emptyMap(),
      ),
      index = index,
      half = CommunityDistHalf,
    )
    val key = entry.key("")
    sections.registerPluginPlan(key, record)
    val configuration = DistPluginExecutionConfiguration(
      key = key,
      packageLabel = "//plugins/x",
      chainClass = "",
      name = plugin,
      componentName = plugin,
      targetPlatform = null,
      descriptorLabel = descriptorLabel,
      descriptorVariant = "",
    )
    return renderDistPluginExecutionTargets(
      owner = sections,
      entry = entry,
      record = record,
      configuration = configuration,
    )
  }
}
