// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.XdlFileTypes
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * Read-side mirror of the toolkit's `xdl.lsp.manifest.ManifestLayout`, plus build-root discovery.
 *
 * The plugin never writes into `.gradle/xdl` — `xdl-gradle-sync` owns that tree. We only need to know
 * whether a manifest exists, which generation is current, and which sources would stale it.
 */
object XdlBuildLayout {
  private const val MANIFEST_PREFIX = "multiverse-v"
  private const val MANIFEST_SUFFIX = ".manifest"

  fun xdlDir(buildRoot: Path): Path = buildRoot.resolve(".gradle").resolve("xdl")
  fun lspDir(buildRoot: Path): Path = xdlDir(buildRoot).resolve("lsp")
  fun universesDir(buildRoot: Path): Path = xdlDir(buildRoot).resolve("universes")
  fun bootstrapDir(buildRoot: Path): Path = xdlDir(buildRoot).resolve("bootstrap")
  fun derivedDir(buildRoot: Path): Path = xdlDir(buildRoot).resolve("derived")

  /** The materialized bootstrap settings schema a sync writes; useful for navigation and diagnostics. */
  fun bootstrapSchema(buildRoot: Path): Path = bootstrapDir(buildRoot).resolve("settings-bootstrap.xdsl")

  fun manifestFileName(generation: Int): String = "$MANIFEST_PREFIX$generation$MANIFEST_SUFFIX"

  /**
   * The highest manifest generation present, or `null` when the build has never been synced.
   * The toolkit writes the manifest last, via atomic rename, so the highest generation is always complete.
   */
  fun latestManifestGeneration(buildRoot: Path): Int? {
    val lspDir = lspDir(buildRoot)
    if (!lspDir.isDirectory()) return null
    return runCatching {
      Files.newDirectoryStream(lspDir).use { entries ->
        entries.filter { it.isRegularFile() }
          .mapNotNull { parseGeneration(it.name) }
          .maxOrNull()
      }
    }.getOrNull()
  }

  fun latestManifest(buildRoot: Path): Path? =
    latestManifestGeneration(buildRoot)?.let { lspDir(buildRoot).resolve(manifestFileName(it)) }

  fun hasManifest(buildRoot: Path): Boolean = latestManifestGeneration(buildRoot) != null

  fun parseGeneration(fileName: String): Int? {
    if (!fileName.startsWith(MANIFEST_PREFIX) || !fileName.endsWith(MANIFEST_SUFFIX)) return null
    val digits = fileName.substring(MANIFEST_PREFIX.length, fileName.length - MANIFEST_SUFFIX.length)
    return digits.toIntOrNull()?.takeIf { it >= 0 }
  }

  /**
   * Walks up from [file] to the nearest directory containing `settings.gradle.xdl`.
   *
   * `<build-dir>` in every toolkit CLI is the build *root* — the directory holding the settings script — never a
   * subproject directory. One sync at the root covers every script in the build, so getting this wrong is the
   * documented cause of spurious `'settings' is not a valid template` errors.
   */
  fun findBuildRoot(file: VirtualFile): Path? {
    var dir: VirtualFile? = if (file.isDirectory) file else file.parent
    while (dir != null) {
      val candidate = dir.findChild(XdlFileTypes.SETTINGS_SCRIPT_NAME)
      if (candidate != null && !candidate.isDirectory) {
        return runCatching { dir!!.toNioPath() }.getOrNull()
      }
      dir = dir.parent
    }
    return null
  }

  /**
   * Best-effort build root for a project that has no file in hand: the project directory itself when it holds a
   * settings script. Used to start a client eagerly and to drive the manual sync action.
   */
  fun findBuildRoot(project: Project): Path? {
    val base = project.guessProjectDir() ?: return null
    return findBuildRoot(base)
  }

  /**
   * The name of [buildRoot] for a progress title or a notification.
   *
   * A project can hold more than one XDL build, and a sync always runs for one build root. The name tells the
   * user which build the message is about. The full path is the fallback, because a filesystem root has no name.
   */
  fun displayName(buildRoot: Path): String = buildRoot.fileName?.toString() ?: buildRoot.toString()

  /** True when [buildRoot] is an XDL build — it has a settings script Gradle would route. */
  fun isXdlBuild(buildRoot: Path): Boolean =
    buildRoot.resolve(XdlFileTypes.SETTINGS_SCRIPT_NAME).isRegularFile()
}
