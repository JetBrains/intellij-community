// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import kotlinx.collections.immutable.persistentListOf
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.entry
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.PluginLayout
import org.junit.jupiter.api.Test

/** The installer facts of a plan: the ZKM runs and the published plugins whose component is per platform. */
@Suppress("DEPRECATION")
class DistInstallerPlanTest {
  /** Gives each name of the content modules as `<name>.jar`, after one fixed jar, as `getPlatformJarNamesToScramble` does. */
  private val zkm = object : DistZkmSupport {
    override fun platformJarNamesToScramble(contentModulesToScramble: Collection<String>): List<String> {
      return (sequenceOf("product.jar") + contentModulesToScramble.asSequence().map { "$it.jar" }).distinct().toList()
    }
  }

  @Test
  fun `the platform run scrambles the placed jars, then the jars of the plugins that scramble with the platform`() {
    val layout = PlatformLayout().apply {
      withModule("intellij.closed", "intellij.closed.jar")
      withModule("intellij.other", "app.jar")
    }
    val coScrambled = PluginLayout.pluginAutoWithCustomDirName("intellij.remote", "remote") { spec ->
      spec.scramble("lib/remote.jar")
      spec.scrambleWithPlatform()
    }
    val bundled = PluginLayout.pluginAutoWithCustomDirName("intellij.bundled", "bundled") { spec ->
      spec.scramble("lib/modules/intellij.bundled.impl.jar")
    }
    val published = PluginLayout.pluginAutoWithCustomDirName("intellij.published", "published") { spec ->
      spec.scramble("lib/published.jar")
    }

    val plan = installerZkmPlan(
      product = "synthetic",
      zkm = zkm,
      contentModulesToScramble = listOf("intellij.closed", "intellij.absent"),
      layout = layout,
      bundledPluginLayouts = listOf(bundled, coScrambled, PluginLayout.pluginAuto("intellij.plain") {}),
      publishedPluginLayouts = listOf(published),
    )

    assertThat(plan.platformJars).containsExactly("lib/intellij.closed.jar", "plugins/remote/lib/remote.jar")
    assertThat(plan.plugins).containsExactly(
      entry("intellij.bundled", InstallerZkmPlugin(directory = "bundled", jars = listOf("plugins/bundled/lib/modules/intellij.bundled.impl.jar"))),
      entry("intellij.published", InstallerZkmPlugin(directory = "published", jars = listOf("plugins/published/lib/published.jar"))),
    )
    assertThat(renderInstallerPlanFields(zkm = plan, zips = InstallerPluginZips(perPlatform = listOf("intellij.native"), hostVariant = emptyList()), indent = "    "))
      .isEqualTo(
        """
        |    installer_zkm = struct(
        |        platform_jars = [
        |            "lib/intellij.closed.jar",
        |            "plugins/remote/lib/remote.jar",
        |        ],
        |        plugins = {
        |            "intellij.bundled": struct(
        |                directory = "bundled",
        |                jars = [
        |                    "plugins/bundled/lib/modules/intellij.bundled.impl.jar",
        |                ],
        |            ),
        |            "intellij.published": struct(
        |                directory = "published",
        |                jars = [
        |                    "plugins/published/lib/published.jar",
        |                ],
        |            ),
        |        },
        |    ),
        |    installer_per_platform_plugins = [
        |        "intellij.native",
        |    ],
        |    installer_host_variant_plugins = [],
        |
        """.trimMargin()
      )
  }

  @Test
  fun `a published plugin that scrambles with the platform fails and names the plugin`() {
    val published = PluginLayout.pluginAutoWithCustomDirName("intellij.remote", "remote") { spec ->
      spec.scramble("lib/remote.jar")
      spec.scrambleWithPlatform()
    }

    assertThatThrownBy {
      installerZkmPlan(
        product = "synthetic",
        zkm = zkm,
        contentModulesToScramble = emptyList(),
        layout = PlatformLayout(),
        bundledPluginLayouts = emptyList(),
        publishedPluginLayouts = listOf(published),
      )
    }.hasMessageContaining("'intellij.remote'")
  }

  @Test
  fun `a per-platform component is per platform with only one-platform layouts, else a host variant`() {
    fun restricted(mainModule: String, os: OsFamily, arch: JvmArchitecture?): PluginLayout {
      return PluginLayout.pluginAuto(mainModule) { spec ->
        spec.bundlingRestrictions.supportedOs = persistentListOf(os)
        arch?.let { spec.bundlingRestrictions.supportedArch = persistentListOf(it) }
      }
    }
    val layouts = listOf(
      restricted("intellij.native", OsFamily.LINUX, JvmArchitecture.x64),
      restricted("intellij.native", OsFamily.MACOS, JvmArchitecture.aarch64),
      PluginLayout.pluginAuto("intellij.agents") { it.bundlingRestrictions.marketplace = true },
      restricted("intellij.laf", OsFamily.WINDOWS, arch = null),
      PluginLayout.pluginAuto("intellij.neutral") {},
    )

    val zips = installerPluginZips(publishedPluginLayouts = layouts, platformComponents = setOf("intellij.native", "intellij.agents", "intellij.laf"))

    assertThat(zips).isEqualTo(InstallerPluginZips(perPlatform = listOf("intellij.native"), hostVariant = listOf("intellij.agents", "intellij.laf")))
  }
}
