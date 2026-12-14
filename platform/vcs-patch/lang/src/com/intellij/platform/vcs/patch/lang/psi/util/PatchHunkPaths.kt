// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi.util

import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import org.jetbrains.annotations.ApiStatus

/**
 * The before and the after path of the hunks after a sequence of path lines.
 * [afterLine] reads the next line. The paths of a line come from [PatchPathLine.pathsOf].
 *
 * - A `diff` line sets the after path to its last path and clears the before path.
 * - A `---` line sets the before path. After a `***` line, it sets the after path, as in a context diff.
 * - A `***` line sets the before path. A `+++` line sets the after path.
 * - `/dev/null` gives a null path.
 * - Another line changes nothing.
 *
 * [contextFileHeader] is true after a `***` file header, up to the next hunk header or `diff` line.
 */
@ApiStatus.Internal
data class PatchHunkPaths(internal val before: String?, internal val after: String?, internal val contextFileHeader: Boolean) {
  /** The path that names the code of the hunks: the after path, or the before path without one. */
  val path: String?
    get() = after ?: before

  /** Returns the paths after the path line [line]. */
  internal fun afterLine(line: CharSequence): PatchHunkPaths {
    val text = line.toString()
    return when {
      text.startsWith("diff ") -> PatchHunkPaths(null, PatchPathLine.pathsOf(text).lastOrNull()?.path, false)
      text.startsWith("*** ") -> PatchHunkPaths(firstPath(text), after, true)
      text.startsWith("--- ") -> if (contextFileHeader) copy(after = firstPath(text)) else copy(before = firstPath(text))
      text.startsWith("+++ ") -> copy(after = firstPath(text))
      else -> this
    }
  }

  /** Returns the paths after a hunk header. */
  internal fun afterHunkHeader(): PatchHunkPaths = if (contextFileHeader) copy(contextFileHeader = false) else this

  private fun firstPath(text: String): String? = PatchPathLine.pathsOf(text).firstOrNull()?.path

  companion object {
    internal val NONE: PatchHunkPaths = PatchHunkPaths(null, null, false)
  }
}
