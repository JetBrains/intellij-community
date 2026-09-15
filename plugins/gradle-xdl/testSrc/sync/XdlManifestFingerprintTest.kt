// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * The fingerprint decides when the IDE offers a re-sync. Two properties matter:
 * it must react to the settings script and plugin descriptors, and it must ignore `.xdsl` schema sources —
 * those are matched by live globs and re-syncing for them would be pure noise on every keystroke.
 */
class XdlManifestFingerprintTest {

  private fun buildRoot(root: Path): Path {
    root.resolve("settings.gradle.xdl").writeText(
      """
      settings {
        plugins [ { id "com.example.greeting", version "1.0" } ]
        include ["app"]
      }
      """.trimIndent()
    )
    return root
  }

  @Test
  fun `fingerprint is stable for an unchanged build`(@TempDir root: Path) {
    buildRoot(root)
    assertThat(XdlManifestFingerprint.of(root)).isEqualTo(XdlManifestFingerprint.of(root))
  }

  @Test
  fun `a settings script edit changes the fingerprint`(@TempDir root: Path) {
    buildRoot(root)
    val before = XdlManifestFingerprint.of(root)

    root.resolve("settings.gradle.xdl").writeText(
      """
      settings {
        plugins [ { id "com.example.greeting", version "1.0" }, { id "com.example.extra", version "2.0" } ]
        include ["app", "lib"]
      }
      """.trimIndent()
    )

    assertThat(XdlManifestFingerprint.of(root)).isNotEqualTo(before)
  }

  @Test
  fun `a plugin descriptor edit changes the fingerprint`(@TempDir root: Path) {
    buildRoot(root)
    val descriptor = root.resolve("build-logic/src/main/xdl/com.example.greeting.xdl")
    descriptor.parent.createDirectories()
    descriptor.writeText("plugin { displayName \"Greeting\" }")
    val before = XdlManifestFingerprint.of(root)

    descriptor.writeText(
      """
      plugin {
        displayName "Greeting"
        defaults [ greetingApp { greeting "Hi" } ]
      }
      """.trimIndent()
    )

    assertThat(XdlManifestFingerprint.of(root)).isNotEqualTo(before)
  }

  @Test
  fun `editing a schema source does not change the fingerprint`(@TempDir root: Path) {
    buildRoot(root)
    val schema = root.resolve("build-logic/src/main/xdl/demo-plugin.xdsl")
    schema.parent.createDirectories()
    schema.writeText("template GreetingApp { greetingApp { recipient: String } }")
    val before = XdlManifestFingerprint.of(root)

    // Selectors are live globs: a schema edit is picked up by the server without a re-sync.
    schema.writeText(
      "template GreetingApp { greetingApp { recipient: String\n greeting: String = \"Hello\" } }"
    )

    assertThat(XdlManifestFingerprint.of(root)).isEqualTo(before)
  }

  @Test
  fun `adding a schema source does not change the fingerprint`(@TempDir root: Path) {
    buildRoot(root)
    val xdlDir = root.resolve("build-logic/src/main/xdl").createDirectories()
    val before = XdlManifestFingerprint.of(root)

    xdlDir.resolve("another.xdsl").writeText("record Extra { x: Int }")

    assertThat(XdlManifestFingerprint.of(root)).isEqualTo(before)
  }

  @Test
  fun `descriptor discovery skips build output and gradle scripts`(@TempDir root: Path) {
    buildRoot(root)
    val xdlDir = root.resolve("build-logic/src/main/xdl").createDirectories()
    xdlDir.resolve("com.example.greeting.xdl").writeText("plugin { }")
    // A routed Gradle script is not a descriptor even when it sits in an xdl directory.
    xdlDir.resolve("build.gradle.xdl").writeText("greetingApp { }")

    val generated = root.resolve("build/generated/src/main/xdl").createDirectories()
    generated.resolve("com.example.stale.xdl").writeText("plugin { }")

    val descriptors = XdlManifestFingerprint.pluginDescriptors(root).map { it.fileName.toString() }
    assertThat(descriptors).containsExactly("com.example.greeting.xdl")
  }

  @Test
  fun `a build with no descriptors still fingerprints`(@TempDir root: Path) {
    buildRoot(root)
    assertThat(XdlManifestFingerprint.pluginDescriptors(root)).isEmpty()
    assertThat(XdlManifestFingerprint.of(root)).isNotBlank()
  }
}
