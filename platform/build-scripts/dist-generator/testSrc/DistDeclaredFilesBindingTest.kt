// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.intellij.build.dev.LayoutAsset
import org.jetbrains.intellij.build.dev.LayoutAssetOwner
import org.jetbrains.intellij.build.dev.LayoutAssetSource
import org.jetbrains.intellij.build.dev.LayoutAssetSpec
import org.jetbrains.intellij.build.dist.PluginPackingAsset
import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.jps.model.JpsElementFactory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The binding of a callback that copies two or more whole Bazel files. Each file with a mode is a declared file, so no
 * prepared tree covers the common parent of the files, also when that parent is the plugin root.
 */
class DistDeclaredFilesBindingTest {
  @Test
  fun `files of platform directories at the plugin root are declared files`(@TempDir checkout: Path) {
    val bindings = bind(checkout, LayoutAssetSpec(
      sources = listOf(
        LayoutAssetSource.BazelTarget(label = "@tool_extracted//:macos-aarch64/tool", kind = "file", fileName = "tool"),
        LayoutAssetSource.BazelTarget(label = "@tool_extracted//:linux-x86_64/tool", kind = "file", fileName = "tool"),
      ),
      assets = listOf(
        LayoutAsset(destination = "macos-aarch64/tool", sources = listOf(0), mode = 493),
        LayoutAsset(destination = "linux-x86_64/tool", sources = listOf(1), mode = 493),
      ),
    ))

    assertThat(bindings.operations).isEmpty()
    assertThat(bindings.facts.effects).isEmpty()
    assertThat(bindings.facts.declaredAssets.getValue(KEY)).containsExactly(
      PluginPackingAsset(destination = "macos-aarch64/tool", inputs = listOf("layout-source:$KEY:0"), mode = 493, classPath = false),
      PluginPackingAsset(destination = "linux-x86_64/tool", inputs = listOf("layout-source:$KEY:1"), mode = 493, classPath = false),
    )
  }

  @Test
  fun `files without a mode stay a prepared tree`(@TempDir checkout: Path) {
    val bindings = bind(checkout, LayoutAssetSpec(
      sources = listOf(
        LayoutAssetSource.BazelTarget(label = "@tool_extracted//:bin/a", kind = "file", fileName = "a"),
        LayoutAssetSource.BazelTarget(label = "@tool_extracted//:bin/b", kind = "file", fileName = "b"),
      ),
      assets = listOf(
        LayoutAsset(destination = "bin/a", sources = listOf(0)),
        LayoutAsset(destination = "bin/b", sources = listOf(1)),
      ),
    ))

    assertThat(bindings.facts.declaredAssets).isEmpty()
    assertThat(bindings.operations.single().layoutAssets!!.root).isEqualTo("bin")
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

private const val KEY = "platform-resource-generator:0"
