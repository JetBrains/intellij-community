// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.dependencies

import com.intellij.util.io.write
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.name
import kotlin.io.path.setLastModifiedTime

class BuildDependenciesDownloaderCleanupTest {
  @TempDir
  lateinit var tempDir: Path

  @Test
  fun isTimeForCleanup() {
    val cachesDir = tempDir
    val markerFile = cachesDir.resolve(CacheDirCleanup.LAST_CLEANUP_MARKER_FILE_NAME)
    val cleanup = CacheDirCleanup(cachesDir)

    // No marker file
    Assertions.assertTrue(cleanup.runCleanupIfRequired())

    // New marker file
    markerFile.write("")
    Assertions.assertFalse(cleanup.runCleanupIfRequired())

    // Old marker file, 90000 (~1+ day) seconds old
    markerFile.setLastModifiedTime(FileTime.fromMillis(System.currentTimeMillis() - 90000 * 1000))
    Assertions.assertTrue(cleanup.runCleanupIfRequired())
  }

  @Test
  fun cleanupOrphanMarkerFiles() {
    val cachesDir = tempDir
    val cleanup = CacheDirCleanup(cachesDir)

    val dir1 = cachesDir.resolve("dir1")
    Files.createDirectories(dir1)
    cachesDir.resolve("xxx.marked.for.cleanup").write("")
    Assertions.assertEquals("dir1\nxxx.marked.for.cleanup", listDir(cachesDir))

    Assertions.assertTrue(cleanup.runCleanupIfRequired())

    Assertions.assertEquals("dir1", listDir(cachesDir))
  }

  @Test
  fun `do not remove marked files if they were recently updated`() {
    val cachesDir = tempDir
    val cleanup = CacheDirCleanup(cachesDir)

    val dir1 = cachesDir.resolve("dir1")
    Files.createDirectories(dir1)
    cachesDir.resolve("dir1.marked.for.cleanup").write("")

    Assertions.assertEquals("dir1\ndir1.marked.for.cleanup", listDir(cachesDir))

    Assertions.assertTrue(cleanup.runCleanupIfRequired())

    Assertions.assertEquals("dir1", listDir(cachesDir))
  }

  @Test
  fun cleanupProcess() {
    val cachesDir = tempDir
    val markerFile = cachesDir.resolve(CacheDirCleanup.LAST_CLEANUP_MARKER_FILE_NAME)
    val cleanup = CacheDirCleanup(cachesDir)

    val dir1 = cachesDir.resolve("dir1")
    Files.createDirectories(dir1)
    dir1.resolve("xxx").write("xxx")

    val dir2 = cachesDir.resolve("dir2")
    Files.createDirectories(dir2)
    dir2.resolve("xxx").write("xxx")

    Assertions.assertTrue(cleanup.runCleanupIfRequired())

    // Subsequent run should not run at all (no time passed yet, CLEANUP_EVERY_DURATION)
    Assertions.assertFalse(cleanup.runCleanupIfRequired())

    // Nothing cleaned-up
    Assertions.assertEquals("dir1\ndir2", listDir(cachesDir))

    // Mark directory for deletion, 30 days old
    dir1.setLastModifiedTime(FileTime.fromMillis(System.currentTimeMillis() - 86400L * 30 * 1000))
    markerFile.setLastModifiedTime(FileTime.fromMillis(System.currentTimeMillis() - 86400L * 14 * 1000))

    Assertions.assertTrue(cleanup.runCleanupIfRequired())
    // dir1 marked for clean-up
    Assertions.assertEquals("dir1\ndir1.marked.for.cleanup\ndir2", listDir(cachesDir))

    markerFile.setLastModifiedTime(FileTime.fromMillis(System.currentTimeMillis() - 86400L * 14 * 1000))
    Assertions.assertTrue(cleanup.runCleanupIfRequired())

    // dir1 cleaned-up
    Assertions.assertEquals("dir2", listDir(cachesDir))
  }

  private fun listDir(dir: Path): String =
    BuildDependenciesUtil.listDirectory(dir)
      .map { it.name }
      .sorted()
      .filter { it != CacheDirCleanup.LAST_CLEANUP_MARKER_FILE_NAME }
      .joinToString("\n")
}