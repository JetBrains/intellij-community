// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Covers the read-side mirror of the toolkit's `ManifestLayout`. Getting the generation order wrong here means
 * reading a superseded manifest, which presents as phantom "is not a valid root" errors.
 */
class XdlBuildLayoutTest {

  @Test
  fun `layout paths match the toolkit's on-disk contract`(@TempDir root: Path) {
    assertThat(XdlBuildLayout.xdlDir(root)).isEqualTo(root.resolve(".gradle/xdl"))
    assertThat(XdlBuildLayout.lspDir(root)).isEqualTo(root.resolve(".gradle/xdl/lsp"))
    assertThat(XdlBuildLayout.universesDir(root)).isEqualTo(root.resolve(".gradle/xdl/universes"))
    assertThat(XdlBuildLayout.bootstrapDir(root)).isEqualTo(root.resolve(".gradle/xdl/bootstrap"))
    assertThat(XdlBuildLayout.derivedDir(root)).isEqualTo(root.resolve(".gradle/xdl/derived"))
    assertThat(XdlBuildLayout.bootstrapSchema(root))
      .isEqualTo(root.resolve(".gradle/xdl/bootstrap/settings-bootstrap.xdls"))
  }

  @Test
  fun `manifest file names round-trip`() {
    assertThat(XdlBuildLayout.manifestFileName(3)).isEqualTo("multiverse-v3.manifest")
    assertThat(XdlBuildLayout.parseGeneration("multiverse-v3.manifest")).isEqualTo(3)
    assertThat(XdlBuildLayout.parseGeneration("multiverse-v0.manifest")).isEqualTo(0)
    assertThat(XdlBuildLayout.parseGeneration("multiverse-v12.manifest")).isEqualTo(12)
  }

  @Test
  fun `non-manifest file names are rejected`() {
    assertThat(XdlBuildLayout.parseGeneration("multiverse-v.manifest")).isNull()
    assertThat(XdlBuildLayout.parseGeneration("multiverse-vX.manifest")).isNull()
    assertThat(XdlBuildLayout.parseGeneration("multiverse-v1.manifest.tmp")).isNull()
    assertThat(XdlBuildLayout.parseGeneration("universe-v1.manifest")).isNull()
    assertThat(XdlBuildLayout.parseGeneration("multiverse-v-1.manifest")).isNull()
  }

  @Test
  fun `no manifest means never synced`(@TempDir root: Path) {
    assertThat(XdlBuildLayout.latestManifestGeneration(root)).isNull()
    assertThat(XdlBuildLayout.hasManifest(root)).isFalse()
    assertThat(XdlBuildLayout.latestManifest(root)).isNull()
  }

  @Test
  fun `highest generation wins regardless of listing order`(@TempDir root: Path) {
    val lspDir = XdlBuildLayout.lspDir(root).createDirectories()
    // Deliberately out of lexicographic order: "v10" sorts before "v9" as text.
    listOf(1, 9, 10, 2).forEach { lspDir.resolve(XdlBuildLayout.manifestFileName(it)).writeText("") }

    assertThat(XdlBuildLayout.latestManifestGeneration(root)).isEqualTo(10)
    assertThat(XdlBuildLayout.latestManifest(root))
      .isEqualTo(lspDir.resolve("multiverse-v10.manifest"))
    assertThat(XdlBuildLayout.hasManifest(root)).isTrue()
  }

  @Test
  fun `unrelated files in the lsp directory are ignored`(@TempDir root: Path) {
    val lspDir = XdlBuildLayout.lspDir(root).createDirectories()
    lspDir.resolve("multiverse-v2.manifest").writeText("")
    lspDir.resolve("notes.txt").writeText("")
    lspDir.resolve("explain").createDirectories()

    assertThat(XdlBuildLayout.latestManifestGeneration(root)).isEqualTo(2)
  }

  @Test
  fun `a build root is recognised by its settings script`(@TempDir root: Path) {
    assertThat(XdlBuildLayout.isXdlBuild(root)).isFalse()

    root.resolve("settings.gradle.xdl").writeText("settings { }")
    assertThat(XdlBuildLayout.isXdlBuild(root)).isTrue()
  }

  @Test
  fun `a Groovy build is not an XDL build`(@TempDir root: Path) {
    root.resolve("settings.gradle").writeText("rootProject.name = 'x'")
    assertThat(XdlBuildLayout.isXdlBuild(root)).isFalse()
  }

  @Test
  fun `the display name of a build root is its directory name`(@TempDir root: Path) {
    val buildRoot = root.resolve("nested").resolve("my-build")

    assertThat(XdlBuildLayout.displayName(buildRoot)).isEqualTo("my-build")
  }

  @Test
  fun `the display name of a filesystem root is its path`() {
    val filesystemRoot = Path.of(".").toAbsolutePath().root

    assertThat(XdlBuildLayout.displayName(filesystemRoot)).isEqualTo(filesystemRoot.toString())
  }
}
