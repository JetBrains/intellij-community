// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.ApplicationInfoProperties
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.DistArchiveTree
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.OsSpecificDistFile
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.SharedDistFile
import org.jetbrains.intellij.build.dev.LayoutAssetSource
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Placement of shared and OS-specific platform assets across operating systems, including macOS app bundle root rules.
 */
class DistPlatformAssetsTest {
  @TempDir
  lateinit var root: Path

  private val unusedBinder = object : DistAssetBinder {
    override fun bind(source: LayoutAssetSource, index: DistBazelIndex) = error("unused")
    override fun bindArchiveTree(source: LayoutAssetSource, index: DistBazelIndex) = error("unused")
    override fun sectionStatements(requests: List<DistPluginRequest>, index: DistBazelIndex) = error("unused")
  }

  private fun testProperties(
    prefix: String,
    shared: List<SharedDistFile> = emptyList(),
    osSpecific: (OsFamily, JvmArchitecture) -> List<OsSpecificDistFile> = { _, _ -> emptyList() },
    osSpecificTrees: (OsFamily, JvmArchitecture) -> List<DistArchiveTree> = { _, _ -> emptyList() },
  ): ProductProperties = TestProperties(prefix, shared, osSpecific, osSpecificTrees)

  private open class TestProperties(
    prefix: String,
    private val shared: List<SharedDistFile> = emptyList(),
    private val osSpecific: (OsFamily, JvmArchitecture) -> List<OsSpecificDistFile> = { _, _ -> emptyList() },
    private val osSpecificTrees: (OsFamily, JvmArchitecture) -> List<DistArchiveTree> = { _, _ -> emptyList() },
  ) : ProductProperties() {
    init {
      platformPrefix = prefix
    }

    override val baseFileName: String = "synthetic"
    override fun getBaseArtifactName(appInfo: ApplicationInfoProperties, buildNumber: String): String = "synthetic"
    override fun createWindowsCustomizer(projectHome: Path) = null
    override fun createLinuxCustomizer(projectHome: Path) = null
    override fun createMacCustomizer(projectHome: Path) = null
    override fun getProductContentDescriptor() = null
    override fun sharedDistFiles(): List<SharedDistFile> = shared
    override fun additionalOsSpecificFiles(os: OsFamily, arch: JvmArchitecture): List<OsSpecificDistFile> = osSpecific(os, arch)
    override fun additionalOsSpecificArchiveTrees(os: OsFamily, arch: JvmArchitecture): List<DistArchiveTree> = osSpecificTrees(os, arch)
  }

  private fun prepareCheckout(): DistBazelIndex {
    val community = root.resolve("community")
    Files.createDirectories(community.resolve("bin/linux/amd64"))
    Files.createDirectories(community.resolve("bin/linux/aarch64"))
    Files.createDirectories(community.resolve("bin/mac/amd64"))
    Files.createDirectories(community.resolve("bin/mac/aarch64"))
    Files.createDirectories(community.resolve("bin/win/amd64"))
    Files.createDirectories(community.resolve("bin/win/aarch64"))
    Files.createDirectories(community.resolve("license"))
    return syntheticIndex(root)
  }

  @Test
  fun `root txt shared dist files go to Resources on macOS app and stay at root on Linux and Windows`() {
    val index = prepareCheckout()
    val properties = testProperties(
      prefix = "Idea",
      shared = listOf(
        SharedDistFile(label = "@community//:LICENSE.txt", relativePath = "LICENSE.txt") { _, _ -> },
        SharedDistFile(label = "@community//:NOTICE.txt", relativePath = "NOTICE.txt") { _, _ -> },
        SharedDistFile(label = "@community//:custom.txt", relativePath = "license/custom.txt") { _, _ -> },
      ),
    )

    val assets = collectPlatformAssets(PlatformLayout(), properties, index, unusedBinder)

    for (platform in listOf("darwin_aarch64", "darwin_x64")) {
      assertThat(assets.files.getValue(platform).map { it.path })
        .contains("Resources/LICENSE.txt", "Resources/NOTICE.txt", "license/custom.txt")
        .doesNotContain("LICENSE.txt", "NOTICE.txt")
    }
    for (platform in listOf("linux_aarch64", "linux_x64", "windows_aarch64", "windows_x64")) {
      assertThat(assets.files.getValue(platform).map { it.path })
        .contains("LICENSE.txt", "NOTICE.txt", "license/custom.txt")
        .doesNotContain("Resources/LICENSE.txt", "Resources/NOTICE.txt")
    }
  }

  @Test
  fun `language server keeps root txt shared dist files at root on macOS`() {
    val index = prepareCheckout()
    val properties = testProperties(
      prefix = "IntelliJServer",
      shared = listOf(
        SharedDistFile(label = "@community//:NOTICE.txt", relativePath = "NOTICE.txt") { _, _ -> },
      ),
    )

    val assets = collectPlatformAssets(PlatformLayout(), properties, index, unusedBinder)

    for (platform in listOf("darwin_aarch64", "darwin_x64")) {
      assertThat(assets.files.getValue(platform).map { it.path })
        .contains("NOTICE.txt")
        .doesNotContain("Resources/NOTICE.txt")
    }
  }

  @Test
  fun `non-txt root files other than Info plist are rejected on macOS app`() {
    val index = prepareCheckout()
    val sharedProperties = testProperties(
      prefix = "Idea",
      shared = listOf(
        SharedDistFile(label = "@community//:README.md", relativePath = "README.md") { _, _ -> },
      ),
    )

    assertThatThrownBy { collectPlatformAssets(PlatformLayout(), sharedProperties, index, unusedBinder) }
      .hasMessageContaining("Only Info.plist is allowed at the root of Contents/")
      .hasMessageContaining("README.md")

    val osSpecificProperties = testProperties(
      prefix = "Idea",
      osSpecific = { os, _ ->
        if (os == OsFamily.MACOS) {
          listOf(OsSpecificDistFile(label = "@community//:extra.dat", relativePath = "extra.dat") { root.resolve("extra.dat") })
        }
        else {
          emptyList()
        }
      },
    )

    assertThatThrownBy { collectPlatformAssets(PlatformLayout(), osSpecificProperties, index, unusedBinder) }
      .hasMessageContaining("Only Info.plist is allowed at the root of Contents/")
      .hasMessageContaining("extra.dat")
  }

  @Test
  fun `an OS-specific archive tree goes to its platform only`() {
    val properties = testProperties(
      prefix = "Idea",
      osSpecificTrees = { os, arch ->
        if (os == OsFamily.WINDOWS && arch == JvmArchitecture.x64) {
          listOf(DistArchiveTree(repository = "tool_extracted", relativePath = "tools") { _, _ -> })
        }
        else {
          emptyList()
        }
      },
    )

    val assets = collectPlatformAssets(PlatformLayout(), properties, prepareCheckout(), unusedBinder)

    assertThat(assets.archiveTrees.mapValues { (_, trees) -> trees.map { it.repository to it.directory } })
      .isEqualTo(mapOf("windows_x64" to listOf("tool_extracted" to "tools")))
  }

  @Test
  fun `a product that overrides registerDistFiles is refused`() {
    val properties = object : TestProperties("Idea") {
      override fun registerDistFiles(context: BuildContext) {
      }
    }

    assertThatThrownBy { collectPlatformAssets(PlatformLayout(), properties, prepareCheckout(), unusedBinder) }
      .hasMessageContaining("overrides registerDistFiles")
      .hasMessageContaining("sharedDistFiles")
  }
}
