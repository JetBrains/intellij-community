// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.dev.LayoutAsset
import org.jetbrains.intellij.build.dev.LayoutAssetOwner
import org.jetbrains.intellij.build.dev.LayoutAssetSource
import org.jetbrains.intellij.build.dev.LayoutAssetSpec
import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.jps.model.JpsElementFactory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The binding of a [LayoutAssetSource.BazelTarget] with a condition. The raw input keeps the condition, and the asset
 * copies the whole source with no operation, so `dist_complex_plugin` can omit it by its destination.
 */
class DistConditionalSourceTest {
  @Test
  fun `a conditional file is a declared asset whose input keeps the condition`(@TempDir checkout: Path) {
    val bindings = bind(checkout, LayoutAssetSpec(
      sources = listOf(LayoutAssetSource.BazelTarget(label = "@tool_extracted//:bin/tool", kind = "file", fileName = "tool", condition = CONDITION)),
      assets = listOf(LayoutAsset(destination = "tool/bin/tool", sources = listOf(0), mode = 493)),
    ))

    val input = bindings.catalogueFacts.additionalInputs.single()
    assertThat(input).isEqualTo(DistPluginRawInput(id = "layout-source:$KEY:0", label = "@tool_extracted//:bin/tool", kind = "file", fileName = "tool", condition = CONDITION))
    assertThat(bindings.operations).isEmpty()
    val asset = bindings.facts.declaredAssets.getValue(KEY).single()
    assertThat(asset.destination).isEqualTo("tool/bin/tool")
    assertThat(asset.inputs).containsExactly(input.id)
    assertThat(asset.mode).isEqualTo(493)
  }

  @Test
  fun `a conditional source tree is a declared tree whose input keeps the condition`(@TempDir checkout: Path) {
    val bindings = bind(checkout, LayoutAssetSpec(
      sources = listOf(LayoutAssetSource.BazelTarget(
        label = "@tool_license_extracted//:files",
        kind = "directory",
        fileName = "license",
        prefix = "license",
        condition = CONDITION,
      )),
      assets = listOf(LayoutAsset(destination = "tool/license", sources = listOf(0))),
    ))

    val input = bindings.catalogueFacts.additionalInputs.single()
    assertThat(input.condition).isEqualTo(CONDITION)
    assertThat(input.sourceTreePrefix).isEqualTo("license")
    assertThat(bindings.operations).isEmpty()
    val asset = bindings.facts.declaredAssets.getValue(KEY).single()
    assertThat(asset.kind).isEqualTo("tree")
    assertThat(asset.inputs).containsExactly(input.id)
  }

  @Test
  fun `a conditional source that an operation reads is refused`(@TempDir checkout: Path) {
    val spec = LayoutAssetSpec(
      sources = listOf(
        LayoutAssetSource.BazelTarget(label = "@tool_extracted//:bin/tool", kind = "file", fileName = "tool", condition = CONDITION),
        LayoutAssetSource.BazelTarget(label = "@other_extracted//:bin/other", kind = "file", fileName = "other"),
      ),
      assets = listOf(
        LayoutAsset(destination = "tool/bin/tool", sources = listOf(0)),
        LayoutAsset(destination = "tool/bin/other", sources = listOf(1)),
      ),
    )

    assertThatThrownBy { bind(checkout, spec) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessage("Layout callback '$KEY' reads a conditional source, so it must copy that one source whole and nothing else")
  }

  private fun bind(checkout: Path, spec: LayoutAssetSpec): GeneratedLayoutAssetBindings {
    val owner = object : LayoutAssetOwner {
      override val layoutAssetSpec: LayoutAssetSpec = spec
    }
    return generateLayoutAssetBindings(
      key = KEY,
      owner = owner,
      requestedFormat = "tree",
      index = DistBazelIndex(
        targets = BazelTargetsInfo.TargetsFile(modules = emptyMap(), projectLibraries = emptyMap(), pluginDistributionTargets = emptyMap()),
        projectRoot = checkout,
      ),
      binder = CommunityDistHalf.assetBinder,
      outputProvider = SourceRootModuleOutputProvider(JpsElementFactory.getInstance().createModel().project),
    )
  }
}

private const val KEY = "resource-generator:0"

private const val CONDITION = "@community//tools:bundled"
