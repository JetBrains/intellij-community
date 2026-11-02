// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.XdlFileTypes
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes

/**
 * Fingerprints the inputs whose change stales a build's schema manifest.
 *
 * Exactly two kinds of input are snapshotted at sync time, per the toolkit's re-sync rules:
 *  - `settings.gradle.xdl` — a change to `pluginManagement`, `plugins`, or `include` changes which plugins and
 *    builds compose the schema universe;
 *  - `<plugin-id>.xdl` descriptors — a plugin's defaults and presets are snapshotted into the manifest, so a
 *    consumer build does not see a descriptor edit until it re-syncs.
 *
 * Schema sources (`.xdls`) are excluded on purpose: universe selectors are live globs re-matched at read time,
 * so adding or editing a schema takes effect immediately and does not even change a universe's content address.
 */
object XdlManifestFingerprint {
  private const val DESCRIPTOR_SCAN_DEPTH = 6
  private val SKIPPED_DIRS = setOf("build", "out", "node_modules", "target")

  fun of(buildRoot: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.absorb(buildRoot.resolve(XdlFileTypes.SETTINGS_SCRIPT_NAME), "settings")
    for (descriptor in pluginDescriptors(buildRoot)) {
      val label = runCatching { buildRoot.relativize(descriptor).toString() }.getOrDefault(descriptor.toString())
      digest.absorb(descriptor, label)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private fun MessageDigest.absorb(file: Path, label: String) {
    update(label.toByteArray())
    if (file.isRegularFile()) {
      update(runCatching { file.readBytes() }.getOrDefault(ByteArray(0)))
    }
  }

  /**
   * Plugin descriptors live at `<project>/src/main/xdl/<plugin-id>.xdl`. A build's plugin projects are usually
   * included builds (the `build-logic` pattern), so scan a bounded depth rather than the whole tree.
   * Discovery inside an `xdl` directory is non-recursive, matching `xdlCodegen`.
   */
  fun pluginDescriptors(buildRoot: Path): List<Path> {
    val found = mutableListOf<Path>()

    fun scan(dir: Path, depth: Int) {
      if (depth > DESCRIPTOR_SCAN_DEPTH || !dir.isDirectory()) return
      val entries = runCatching { dir.listDirectoryEntries() }.getOrNull() ?: return
      for (entry in entries) {
        if (!entry.isDirectory()) continue
        val name = entry.fileName?.toString() ?: continue
        if (name in SKIPPED_DIRS || name.startsWith(".")) continue
        if (name == "xdl") {
          found += runCatching { entry.listDirectoryEntries("*.xdl") }.getOrDefault(emptyList())
            .filter { it.isRegularFile() && !it.fileName.toString().endsWith(".gradle.xdl") }
          continue
        }
        scan(entry, depth + 1)
      }
    }

    scan(buildRoot, 0)
    return found.sortedBy { it.toString() }
  }
}

/** Parses `xdl-gradle-sync` output. Kept separate from the service so it can be tested without a project. */
object XdlSyncOutput {
  /**
   * The CLI walks the exception cause chain and prints each distinct message to stderr, prefixed
   * `xdl-gradle-sync:` with `caused by:` continuations. The real cause is usually not on line one, so every
   * line is preserved rather than just the first.
   */
  fun parseFailureMessages(stderr: String, exitCode: Int, fallback: (Int) -> String): List<String> {
    val messages = stderr.lineSequence()
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .map { it.removePrefix("xdl-gradle-sync:").trim() }
      .filter { it.isNotEmpty() }
      .toList()
    return messages.ifEmpty { listOf(fallback(exitCode)) }
  }
}
