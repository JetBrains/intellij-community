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
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** The installer facts of a plan: the ZKM runs and the published plugins whose component is per platform. */
@Suppress("DEPRECATION")
class DistInstallerPlanTest {
  @TempDir
  lateinit var root: Path

  /** Gives each name of the content modules as `<name>.jar`, after one fixed jar, as `getPlatformJarNamesToScramble` does. */
  private val zkm = object : DistZkmSupport {
    override fun platformJarNamesToScramble(contentModulesToScramble: Collection<String>): List<String> {
      return (sequenceOf("product.jar") + contentModulesToScramble.asSequence().map { "$it.jar" }).distinct().toList()
    }
  }

  @Test
  fun `the platform run scrambles the placed jars and the co-scrambled jars, and each other scrambled plugin has a run of its own`() {
    val layout = PlatformLayout().apply {
      withModule("intellij.closed", "intellij.closed.jar")
      withModule("intellij.other", "app.jar")
    }
    val coScrambled = PluginLayout.pluginAutoWithCustomDirName("intellij.remote", "remote") { spec ->
      spec.scramble("lib/remote.jar")
      spec.scrambleWithPlatform()
      spec.coScrambleZkmScriptInclude("../remote/script.zkm.include")
    }
    val bundled = PluginLayout.pluginAutoWithCustomDirName("intellij.bundled", "bundled") { spec ->
      spec.scramble("lib/modules/intellij.bundled.impl.jar")
    }
    val published = PluginLayout.pluginAutoWithCustomDirName("intellij.published", "published") { spec ->
      spec.scramble("lib/published.jar")
      spec.zkmScriptStub("../published/script.zkm.stub")
      spec.scrambleClasspathPlugin("intellij.base")
      spec.scrambleSkip("lib/published.jar", "com/acme/statistics/*.class")
      spec.excludeFromScrambleClasspath("product.jar")
    }
    val publishedWithDefaultStub = PluginLayout.pluginAutoWithCustomDirName("intellij.other", "other") { spec ->
      spec.scramble("lib/other.jar")
    }

    // The default stub of `intellij.other` exists, and the default stub of `intellij.bundled` does not.
    Files.createDirectories(root.resolve("plugins/other/build"))
    Files.writeString(root.resolve("plugins/other/build/script.zkm.stub"), "")

    val plan = plan(
      layout = layout,
      bundledPluginLayouts = listOf(bundled, coScrambled, PluginLayout.pluginAuto("intellij.plain") {}),
      publishedPluginLayouts = listOf(published, publishedWithDefaultStub),
    )

    assertThat(plan).isEqualTo(InstallerZkmPlan(
      platformJars = listOf("lib/intellij.closed.jar"),
      coScrambleJars = listOf("plugins/remote/lib/remote.jar"),
      scriptStub = "//build/conf:script.zkm.stub",
      coScrambleScriptIncludes = listOf("//remote:script.zkm.include"),
      plugins = mapOf(
        "intellij.bundled" to InstallerZkmPlugin(
          directory = "bundled",
          jars = listOf("plugins/bundled/lib/modules/intellij.bundled.impl.jar"),
          scriptStub = null,
          classpathPlugins = emptyList(),
          bundled = true,
        ),
        "intellij.other" to InstallerZkmPlugin(
          directory = "other",
          jars = listOf("plugins/other/lib/other.jar"),
          scriptStub = "//plugins/other/build:script.zkm.stub",
          classpathPlugins = emptyList(),
          bundled = false,
        ),
        "intellij.published" to InstallerZkmPlugin(
          directory = "published",
          jars = listOf("plugins/published/lib/published.jar"),
          scriptStub = "//published:script.zkm.stub",
          classpathPlugins = listOf("intellij.base"),
          bundled = false,
          scrambleSkip = listOf(InstallerZkmSkip(jar = "plugins/published/lib/published.jar", classFilter = "com/acme/statistics/*.class")),
          classpathExclusions = listOf("product.jar"),
        ),
      ),
    ))
    assertThat(renderInstallerPlanFields(zkm = plan, zips = InstallerPluginZips(perPlatform = listOf("intellij.native"), hostVariant = emptyList()), indent = "    "))
      .isEqualTo(
        """
        |    installer_zkm = struct(
        |        platform_jars = [
        |            "lib/intellij.closed.jar",
        |        ],
        |        co_scramble_jars = [
        |            "plugins/remote/lib/remote.jar",
        |        ],
        |        script_stub = "//build/conf:script.zkm.stub",
        |        co_scramble_script_includes = [
        |            "//remote:script.zkm.include",
        |        ],
        |        plugins = {
        |            "intellij.bundled": struct(
        |                directory = "bundled",
        |                jars = [
        |                    "plugins/bundled/lib/modules/intellij.bundled.impl.jar",
        |                ],
        |                script_stub = None,
        |                classpath_plugins = [],
        |                bundled = True,
        |                scramble_skip = [],
        |                classpath_exclusions = [],
        |            ),
        |            "intellij.other": struct(
        |                directory = "other",
        |                jars = [
        |                    "plugins/other/lib/other.jar",
        |                ],
        |                script_stub = "//plugins/other/build:script.zkm.stub",
        |                classpath_plugins = [],
        |                bundled = False,
        |                scramble_skip = [],
        |                classpath_exclusions = [],
        |            ),
        |            "intellij.published": struct(
        |                directory = "published",
        |                jars = [
        |                    "plugins/published/lib/published.jar",
        |                ],
        |                script_stub = "//published:script.zkm.stub",
        |                classpath_plugins = [
        |                    "intellij.base",
        |                ],
        |                bundled = False,
        |                scramble_skip = [
        |                    struct(jar = "plugins/published/lib/published.jar", class_filter = "com/acme/statistics/*.class"),
        |                ],
        |                classpath_exclusions = [
        |                    "product.jar",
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
  fun `the platform run scrambles a jar that only a project library fills`() {
    val layout = PlatformLayout().apply {
      withModule("intellij.closed", "intellij.closed.jar")
      withProjectLibrary(libraryName = "yFiles", jarName = "product.jar")
    }

    assertThat(plan(layout = layout).platformJars).containsExactly("lib/product.jar", "lib/intellij.closed.jar")
  }

  @Test
  fun `the platform run takes the alternative script stub of the product`() {
    val properties = SyntheticProductProperties().apply { alternativeScrambleStubPath = root.resolve("split/script.zkm.stub") }

    assertThat(plan(properties = properties).scriptStub).isEqualTo("//split:script.zkm.stub")
  }

  @Test
  fun `a published plugin that scrambles with the platform fails and names the plugin`() {
    val published = PluginLayout.pluginAutoWithCustomDirName("intellij.remote", "remote") { spec ->
      spec.scramble("lib/remote.jar")
      spec.scrambleWithPlatform()
    }

    assertThatThrownBy { plan(publishedPluginLayouts = listOf(published)) }.hasMessageContaining("'intellij.remote'")
  }

  @Test
  fun `a published plugin with a part of a classpath plugin fails and names the plugin`() {
    val published = PluginLayout.pluginAutoWithCustomDirName("intellij.published", "published") { spec ->
      spec.scramble("lib/published.jar")
      spec.scrambleClasspathPlugin("intellij.base", "lib/modules")
    }

    assertThatThrownBy { plan(publishedPluginLayouts = listOf(published)) }.hasMessageContaining("'intellij.published'")
  }

  /** The plan of a product below [root]. A label is the path relative to [root] with the file name after a colon. */
  private fun plan(
    properties: SyntheticProductProperties = SyntheticProductProperties(),
    layout: PlatformLayout = PlatformLayout(),
    bundledPluginLayouts: List<PluginLayout> = emptyList(),
    publishedPluginLayouts: List<PluginLayout> = emptyList(),
  ): InstallerZkmPlan {
    return installerZkmPlan(
      product = "synthetic",
      properties = properties,
      zkm = zkm,
      contentModulesToScramble = listOf("intellij.closed", "intellij.absent"),
      layout = layout,
      bundledPluginLayouts = bundledPluginLayouts,
      publishedPluginLayouts = publishedPluginLayouts,
      communityRoot = root.resolve("community"),
      projectRoot = root,
      label = { file -> "//${root.relativize(file.parent).invariantSeparatorsPathString}:${file.fileName}" },
    )
  }

  @Test
  fun `a per-platform component is per platform with only one-platform layouts beside a marketplace layout, else a host variant`() {
    fun restricted(mainModule: String, os: OsFamily, arch: JvmArchitecture?): PluginLayout {
      return PluginLayout.pluginAuto(mainModule) { spec ->
        spec.bundlingRestrictions.supportedOs = persistentListOf(os)
        arch?.let { spec.bundlingRestrictions.supportedArch = persistentListOf(it) }
      }
    }
    val layouts = listOf(
      restricted("intellij.native", OsFamily.LINUX, JvmArchitecture.x64),
      restricted("intellij.native", OsFamily.MACOS, JvmArchitecture.aarch64),
      PluginLayout.pluginAuto("intellij.native") { it.bundlingRestrictions.marketplace = true },
      PluginLayout.pluginAuto("intellij.agents") { it.bundlingRestrictions.marketplace = true },
      restricted("intellij.laf", OsFamily.WINDOWS, arch = null),
      PluginLayout.pluginAuto("intellij.neutral") {},
    )

    val zips = installerPluginZips(publishedPluginLayouts = layouts, platformComponents = setOf("intellij.native", "intellij.agents", "intellij.laf"))

    assertThat(zips).isEqualTo(InstallerPluginZips(perPlatform = listOf("intellij.native"), hostVariant = listOf("intellij.agents", "intellij.laf")))
  }

  @Test
  fun `a published variant is a neutral zip, the only one of a host variant plugin, and of a plugin without a platform component it fails`() {
    val layouts = listOf(
      PluginLayout.pluginAuto("intellij.native") { spec ->
        spec.bundlingRestrictions.supportedOs = persistentListOf(OsFamily.LINUX)
        spec.bundlingRestrictions.supportedArch = persistentListOf(JvmArchitecture.x64)
      },
      PluginLayout.pluginAuto("intellij.native") { it.bundlingRestrictions.marketplace = true },
      PluginLayout.pluginAuto("intellij.agents") { it.bundlingRestrictions.marketplace = true },
      PluginLayout.pluginAuto("intellij.chatter") {},
      PluginLayout.pluginAuto("intellij.neutral") {},
    )
    val native = "//build/dist-descriptors/intellij.native:intellij.native.Example-published_component"
    val chatter = "//build/dist-descriptors/intellij.chatter:intellij.chatter.Example-published_component"
    val components = setOf("intellij.native", "intellij.agents", "intellij.chatter")

    val zips = installerPluginZips(layouts, components, mapOf("intellij.native" to native, "intellij.chatter" to chatter))

    assertThat(zips.neutral).containsExactly(entry("intellij.chatter", chatter), entry("intellij.native", native))
    assertThat(renderInstallerPlanFields(zkm = null, zips = zips, indent = "    ")).isEqualTo(
      """
      |    installer_per_platform_plugins = [
      |        "intellij.native",
      |    ],
      |    installer_host_variant_plugins = [
      |        "intellij.agents",
      |    ],
      |    installer_neutral_plugins = {
      |        "intellij.chatter": "$chatter",
      |        "intellij.native": "$native",
      |    },
      |
      """.trimMargin()
    )
    assertThatThrownBy { installerPluginZips(layouts, components, mapOf("intellij.neutral" to native)) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("intellij.neutral")
  }
}
