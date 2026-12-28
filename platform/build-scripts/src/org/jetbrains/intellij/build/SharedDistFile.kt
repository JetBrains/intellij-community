// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import java.nio.file.Path

/**
 * One file that [ProductProperties.sharedDistFiles] declares for the distributions of every OS and architecture.
 *
 * [label] is the Bazel label of the file. A split distribution places the output of the label at [relativePath] on every
 * platform, and gives it the executable bit when [executable] is `true`.
 *
 * The build scripts read no Bazel output here. They call [write] once with the path of the file in the directory that all
 * distributions share, so the file goes into the home of each OS and into the cross-platform zip. A complete dev build
 * calls [write] only when [classicDev] is `true`: it launches the IDE and ships nothing.
 */
class SharedDistFile(
  @JvmField val label: String,
  @JvmField val relativePath: String,
  @JvmField val executable: Boolean = false,
  @JvmField val classicDev: Boolean = false,
  private val writer: (target: Path, context: BuildContext) -> Unit,
) {
  fun write(target: Path, context: BuildContext) {
    writer(target, context)
  }

  override fun toString(): String = "$label -> $relativePath"
}

/**
 * One extracted archive tree of the distributions of a product. [ProductProperties.sharedDistArchiveTrees] declares it for
 * every OS and architecture, and [ProductProperties.additionalOsSpecificArchiveTrees] for one of them.
 *
 * [repository] is the name of an `extracted_download_repo` with an executable list. A split distribution places the
 * selected files of that repository below [relativePath].
 *
 * The build scripts read no Bazel output here. They call [write] with the target directory in the directory that all
 * distributions share, or in the directory of the one distribution. [classicDev] has the meaning that it has in
 * [SharedDistFile].
 */
class DistArchiveTree(
  @JvmField val repository: String,
  @JvmField val relativePath: String,
  @JvmField val includes: List<String> = emptyList(),
  @JvmField val executables: List<String> = emptyList(),
  @JvmField val classicDev: Boolean = false,
  private val writer: (targetDir: Path, context: BuildContext) -> Unit,
) {
  fun write(targetDir: Path, context: BuildContext) {
    writer(targetDir, context)
  }

  override fun toString(): String = "@$repository -> $relativePath"
}
