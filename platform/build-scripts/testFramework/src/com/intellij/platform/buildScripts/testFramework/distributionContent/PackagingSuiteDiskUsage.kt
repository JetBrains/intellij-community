// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.testFramework.distributionContent

import java.io.IOException
import java.nio.file.FileStore
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The size of the regular files under one directory. */
internal data class DirectoryUsage(@JvmField val bytes: Long, @JvmField val files: Long)

/**
 * The disk usage of one packaging suite run.
 *
 * A virtual thread reads the usable space of the file store of [tempDir] once in each [sampleInterval]. It keeps the value
 * at the start, the minimum and the time of the minimum. [recordTarget] adds the size of the build output of one target.
 * [close] stops the sampler and measures the rest of [tempDir] and the jar cache in [jarCacheDir]. [summary] states all of it.
 *
 * The sizes are the sizes of the files, not the allocated blocks. A file system without a reflink, such as ext4 on a CI
 * agent, allocates each copy in full.
 */
internal class PackagingSuiteDiskUsage(
  private val tempDir: Path,
  private val jarCacheDir: Path?,
  sampleInterval: Duration = 1.seconds,
) : AutoCloseable {
  private val fileStore: FileStore = Files.getFileStore(tempDir)
  private val startNanos = System.nanoTime()
  private val startUsable = fileStore.usableSpace
  private var minUsable = startUsable
  private var minNanos = startNanos
  private var closeUsable = -1L
  private val jarCacheAtStart = jarCacheDir?.let(::measureDirectory)
  private var jarCacheAtClose: DirectoryUsage? = null
  private var tempDirRestAtClose: DirectoryUsage? = null
  private val targets = ConcurrentLinkedQueue<Pair<String, DirectoryUsage>>()
  private val stopSignal = CountDownLatch(1)
  private val sampler: Thread = Thread.ofVirtual().name("packaging suite disk usage sampler").start {
    val intervalMillis = sampleInterval.inWholeMilliseconds
    try {
      while (!stopSignal.await(intervalMillis, TimeUnit.MILLISECONDS)) {
        sample()
      }
    }
    catch (_: InterruptedException) {
    }
  }

  /** Reads the usable space now. The sampler calls it once in each interval, and a caller can add a sample at a phase end. */
  @Synchronized
  fun sample() {
    val usable = try {
      fileStore.usableSpace
    }
    catch (_: IOException) {
      return
    }
    if (usable < minUsable) {
      minUsable = usable
      minNanos = System.nanoTime()
    }
  }

  /** Measures the build output [dir] of the target [id]. Call it before the build output is deleted. */
  fun recordTarget(id: String, dir: Path) {
    sample()
    targets.add(id to measureDirectory(dir))
  }

  /** Stops the sampler, then measures the rest of the temp dir and the jar cache. Call it before the temp dir is deleted. */
  override fun close() {
    stopSignal.countDown()
    sampler.join()
    sample()
    synchronized(this) {
      closeUsable = fileStore.usableSpace
      tempDirRestAtClose = measureDirectory(tempDir)
      jarCacheAtClose = jarCacheDir?.let(::measureDirectory)
    }
  }

  @Synchronized
  fun summary(suiteName: String): String {
    return buildString {
      append("Packaging suite '").append(suiteName).append("' disk usage of ").append(tempDir)
      append(" (file store ").append(fileStore.name()).appendLine("):")
      append("  usable space: ").append(formatBytes(startUsable)).append(" at the start, minimum ").append(formatBytes(minUsable))
      append(" at ").append(String.format(Locale.ROOT, "%.1f", (minNanos - startNanos) / 1e9)).append(" s (")
      append(formatBytes(startUsable - minUsable)).append(" below the start)")
      if (closeUsable >= 0) {
        append(", ").append(formatBytes(closeUsable)).append(" at close")
      }
      appendLine()

      val sortedTargets = targets.sortedByDescending { it.second.bytes }
      append("  build output of each target before its deletion, ").append(formatBytes(sortedTargets.sumOf { it.second.bytes }))
      appendLine(" in all:")
      for ((id, usage) in sortedTargets) {
        append("    ").append(id).append(": ").appendLine(formatUsage(usage))
      }

      tempDirRestAtClose?.let { append("  rest of the temp dir at close: ").appendLine(formatUsage(it)) }

      if (jarCacheDir != null) {
        val start = jarCacheAtStart
        val end = jarCacheAtClose
        append("  jar cache ").append(jarCacheDir).append(": ")
        if (start != null) {
          append(formatUsage(start)).append(" at the start")
        }
        if (start != null && end != null) {
          append(", ").append(formatUsage(end)).append(" at close (")
          append(formatSignedBytes(end.bytes - start.bytes)).append(", ")
          append(if (end.files >= start.files) "+" else "").append(end.files - start.files).append(" files)")
        }
        appendLine()
      }
    }
  }
}

internal fun measureDirectory(dir: Path): DirectoryUsage {
  if (Files.notExists(dir)) {
    return DirectoryUsage(bytes = 0, files = 0)
  }

  var bytes = 0L
  var files = 0L
  Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
      if (attrs.isRegularFile) {
        bytes += attrs.size()
        files++
      }
      return FileVisitResult.CONTINUE
    }

    // a concurrent cleanup can delete a file or a directory during the walk
    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE

    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
  })
  return DirectoryUsage(bytes = bytes, files = files)
}

private fun formatUsage(usage: DirectoryUsage): String = "${formatBytes(usage.bytes)} in ${usage.files} files"

private fun formatSignedBytes(bytes: Long): String = if (bytes < 0) "-${formatBytes(-bytes)}" else "+${formatBytes(bytes)}"

internal fun formatBytes(bytes: Long): String {
  return when {
    bytes >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GiB", bytes / (1L shl 30).toDouble())
    else -> String.format(Locale.ROOT, "%.1f MiB", bytes / (1L shl 20).toDouble())
  }
}
