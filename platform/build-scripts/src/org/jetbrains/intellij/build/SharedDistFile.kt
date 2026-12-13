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
 * distributions share, so the file goes into the home of each OS and into the cross-platform zip.
 */
class SharedDistFile(
  @JvmField val label: String,
  @JvmField val relativePath: String,
  @JvmField val executable: Boolean = false,
  private val writer: (target: Path, context: BuildContext) -> Unit,
) {
  fun write(target: Path, context: BuildContext) {
    writer(target, context)
  }

  override fun toString(): String = "$label -> $relativePath"
}
