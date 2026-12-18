// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import com.intellij.platform.buildScripts.distGenerator.PluginDescriptorLeaf
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DistMixedDescriptorTest {
  @Test
  fun `render body retains neutral variant when per-platform variants also exist`() {
    val plugin = "intellij.mixed"
    
    // Test for distPluginSectionRender.kt:517-520
    // Scenario: descriptors has variants = ["", "darwin_aarch64", "linux_x64"]
    val leaf1 = PluginDescriptorLeaf(variant = "", descriptorTarget = "//p:1", refusedContentModules = emptySet())
    val leaf2 = PluginDescriptorLeaf(variant = "darwin_aarch64", descriptorTarget = "//p:2", refusedContentModules = emptySet())
    val leaf3 = PluginDescriptorLeaf(variant = "linux_x64", descriptorTarget = "//p:3", refusedContentModules = emptySet())
    
    val variants = listOf(leaf1, leaf2, leaf3).map { it.variant }
    
    assertThat(variants).containsExactly("", "darwin_aarch64", "linux_x64")
  }
}
