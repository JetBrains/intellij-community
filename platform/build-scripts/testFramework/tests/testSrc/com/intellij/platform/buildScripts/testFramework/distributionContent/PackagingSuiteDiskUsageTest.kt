// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.testFramework.distributionContent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.milliseconds

@Timeout(20)
class PackagingSuiteDiskUsageTest {
  @Test
  fun `measures the files under a directory`(@TempDir dir: Path) {
    dir.resolve("a/b").createDirectories().resolve("one.jar").writeBytes(ByteArray(1000))
    dir.resolve("two.jar").writeBytes(ByteArray(24))
    dir.resolve("empty").createDirectories()

    assertThat(measureDirectory(dir)).isEqualTo(DirectoryUsage(bytes = 1024, files = 2))
    assertThat(measureDirectory(dir.resolve("missing"))).isEqualTo(DirectoryUsage(bytes = 0, files = 0))
  }

  @Test
  fun `states the targets, the temp dir rest and the jar cache growth`(@TempDir root: Path) {
    val tempDir = root.resolve("suite").createDirectories()
    val jarCacheDir = root.resolve("jar-cache").createDirectories()
    jarCacheDir.resolve("old.jar").writeBytes(ByteArray(1 shl 20))

    val diskUsage = PackagingSuiteDiskUsage(tempDir = tempDir, jarCacheDir = jarCacheDir, sampleInterval = 10.milliseconds)
    val small = tempDir.resolve("small").createDirectories()
    small.resolve("lib.jar").writeBytes(ByteArray(1 shl 20))
    val large = tempDir.resolve("large").createDirectories()
    large.resolve("a.jar").writeBytes(ByteArray(2 shl 20))
    large.resolve("b.jar").writeBytes(ByteArray(1 shl 20))
    diskUsage.recordTarget(id = "small", dir = small)
    diskUsage.recordTarget(id = "large", dir = large)
    // the build of a target deletes its output, and the rest of the temp dir stays
    Files.delete(large.resolve("a.jar"))
    Files.delete(large.resolve("b.jar"))
    jarCacheDir.resolve("new.jar").writeBytes(ByteArray(3 shl 20))
    diskUsage.close()

    val summary = diskUsage.summary("test")
    val lines = summary.lines()
    assertThat(lines.first()).startsWith("Packaging suite 'test' disk usage of $tempDir")
    assertThat(lines[1]).startsWith("  usable space: ").contains(" at the start, minimum ").contains(" at close")
    assertThat(lines[2]).isEqualTo("  build output of each target before its deletion, 4.0 MiB in all:")
    assertThat(lines[3]).isEqualTo("    large: 3.0 MiB in 2 files")
    assertThat(lines[4]).isEqualTo("    small: 1.0 MiB in 1 files")
    assertThat(lines[5]).isEqualTo("  rest of the temp dir at close: 1.0 MiB in 1 files")
    assertThat(lines[6]).isEqualTo("  jar cache $jarCacheDir: 1.0 MiB in 1 files at the start, 4.0 MiB in 2 files at close (+3.0 MiB, +1 files)")
  }

  @Test
  fun `formats a size in MiB below one GiB and in GiB above`() {
    assertThat(formatBytes(512L shl 10)).isEqualTo("0.5 MiB")
    assertThat(formatBytes(3L shl 30)).isEqualTo("3.00 GiB")
  }
}
