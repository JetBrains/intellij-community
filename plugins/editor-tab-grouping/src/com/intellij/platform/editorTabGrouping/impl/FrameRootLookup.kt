// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.project.Project
import java.nio.file.Path

/** One folder of [project]. */
internal data class FrameRoot(val path: Path, val project: Project)

/**
 * The folders of the projects of one frame at one moment. A match probes each parent of a path one time.
 *
 * It compares paths as the file system of the path does, and it follows no symbolic link.
 */
internal data class FrameRootLookup(
  private val roots: Map<Path, FrameRootMatch>,
  /** The folders of scratch and Untitled files. A file in them has no project, also when a member holds the folder. */
  private val excluded: Set<Path>,
) {
  /** The deepest folder that holds [path], or `null` when no folder holds it. */
  fun find(path: Path): FrameRootMatch? {
    var match: FrameRootMatch? = null
    var current: Path? = path
    while (current != null) {
      if (current in excluded) return FrameRootMatch.Excluded
      if (match == null) match = roots[current]
      current = current.parent
    }
    return match?.checked()
  }

  /** The member with the folder [path] itself. */
  fun findExact(path: Path): FrameRootMatch? = roots[path]?.checked()

  private fun FrameRootMatch.checked(): FrameRootMatch =
    if (this is FrameRootMatch.Owner && project.isDisposed) FrameRootMatch.Unresolved else this

  companion object {
    fun of(roots: List<FrameRoot>, excluded: Set<Path> = emptySet()): FrameRootLookup {
      val matches = HashMap<Path, FrameRootMatch>(roots.size)
      for (root in roots) {
        val match = FrameRootMatch.Owner(root.project, EditorTabGroupingProvider.projectGroup(root.project))
        val key = root.path.normalize()
        val previous = matches.put(key, match)
        if (previous != null && previous != match) matches[key] = FrameRootMatch.Unresolved
      }
      return FrameRootLookup(matches, excluded)
    }
  }
}

internal sealed interface FrameRootMatch {
  data class Owner(val project: Project, val group: TabGroup) : FrameRootMatch

  /** The folder names no single open project. */
  data object Unresolved : FrameRootMatch

  data object Excluded : FrameRootMatch
}

/** The membership of a tab with [paths] in this frame. */
internal fun FrameRootLookup.membershipOf(paths: TabSourcePaths): TabMembership {
  val ready = when (paths) {
    is TabSourcePaths.Loading -> return TabMembership.Pending
    is TabSourcePaths.Unowned -> return TabMembership.Ungrouped
    is TabSourcePaths.Ready -> paths
  }
  if (ready.ownPath != null && find(ready.ownPath) == FrameRootMatch.Excluded) return TabMembership.Ungrouped
  val matches = ready.paths.mapNotNullTo(HashSet(), ::find)
  // A scope names one member. Its parent is another member, so it is no replacement.
  if (ready.scope != null) matches.add(findExact(ready.scope) ?: return TabMembership.Ungrouped)
  matches.remove(FrameRootMatch.Excluded)
  val owners = matches.filterIsInstance<FrameRootMatch.Owner>()
  return when {
    owners.size > 1 || FrameRootMatch.Unresolved in matches -> TabMembership.Ungrouped
    else -> owners.singleOrNull()?.group ?: TabMembership.Ungrouped
  }
}
