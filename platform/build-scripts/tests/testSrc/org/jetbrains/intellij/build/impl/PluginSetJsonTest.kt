// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.junit.jupiter.api.Test

class PluginSetJsonTest {
  private val pluginSet = parsePluginSetJson(
    """
    {
      "plugins": [
        {"pluginDescriptorModule": "intellij.b", "distDirectory": "_main/b/b_plugin_dist"},
        {"pluginDescriptorModule": "intellij.a"},
        {"pluginDescriptorModule": "intellij.native", "platform": "jvm", "distDirectory": "_main/native/jvm"},
        {"pluginDescriptorModule": "intellij.native", "platform": "linux_x64", "distDirectory": "_main/native/linux_x64"},
        {"pluginDescriptorModule": "intellij.mac", "platform": "darwin_aarch64", "unknownProperty": 1}
      ]
    }
    """.trimIndent()
  )

  @Test
  fun `plugin descriptor modules keep the order of the file and have no repeated module`() {
    assertThat(pluginSet.pluginDescriptorModules).containsExactly("intellij.b", "intellij.a", "intellij.native", "intellij.mac")
  }

  @Test
  fun `an entry without a platform applies to each platform`() {
    assertThat(pluginSet.findEntry("intellij.b", os = null, arch = null)?.distDirectory).isEqualTo("_main/b/b_plugin_dist")
    assertThat(pluginSet.findEntry("intellij.b", OsFamily.WINDOWS, JvmArchitecture.x64)?.distDirectory).isEqualTo("_main/b/b_plugin_dist")
    assertThat(pluginSet.findEntry("intellij.b", OsFamily.OHOS, JvmArchitecture.aarch64)?.distDirectory).isEqualTo("_main/b/b_plugin_dist")
    assertThat(pluginSet.findEntry("intellij.a", OsFamily.LINUX, JvmArchitecture.x64)?.distDirectory).isNull()
  }

  @Test
  fun `a platform-specific plugin gives the entry of the platform`() {
    assertThat(pluginSet.findEntry("intellij.native", os = null, arch = null)?.distDirectory).isEqualTo("_main/native/jvm")
    assertThat(pluginSet.findEntry("intellij.native", OsFamily.LINUX, JvmArchitecture.x64)?.distDirectory).isEqualTo("_main/native/linux_x64")
    assertThat(pluginSet.findEntry("intellij.native", OsFamily.MACOS, JvmArchitecture.aarch64)).isNull()
    assertThat(pluginSet.findEntry("intellij.native", OsFamily.OHOS, JvmArchitecture.aarch64)).isNull()
    assertThat(pluginSet.findEntry("intellij.mac", OsFamily.MACOS, JvmArchitecture.aarch64)?.platform).isEqualTo("darwin_aarch64")
    assertThat(pluginSet.findEntry("intellij.mac", os = null, arch = null)).isNull()
    assertThat(pluginSet.findEntry("intellij.unknown", os = null, arch = null)).isNull()
  }
}
