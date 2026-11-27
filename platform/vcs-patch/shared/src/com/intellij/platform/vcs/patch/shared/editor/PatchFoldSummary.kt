// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.lang.ASTNode
import com.intellij.lang.tree.util.children
import com.intellij.openapi.util.Key
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import org.jetbrains.annotations.ApiStatus

/**
 * The counts of a folded [PatchHunk] or [PatchFileSection]: [hunks] of a section, and the [added] and [removed] lines.
 * [hunks] is 0 for a hunk.
 * [PatchFoldingBuilder] stores the summary of each hunk on its node with [storeForHunk].
 * The stored summary holds the modification stamp of the file, because a reparse can keep a node and change its children.
 * A section gets no stored summary. It adds up the summaries of its hunks.
 */
@ApiStatus.Internal
data class PatchFoldSummary(val hunks: Int, val added: Int, val removed: Int) {
  companion object {
    private val KEY: Key<Stamped> = Key.create("patch.fold.summary")

    /** Counts the lines of [hunk] and stores the summary on its node. */
    internal fun storeForHunk(hunk: ASTNode) {
      hunk.putUserData(KEY, Stamped(stampOf(hunk), ofHunk(hunk)))
    }

    /**
     * Returns the summary of a hunk node or a section node.
     * A hunk gives the stored summary when the file has not changed since, else a new count.
     * A section gives the sum of the summaries of its hunks.
     * A tree without a pass of [PatchFoldingBuilder] has no summary on its nodes, such as the tree of a split mode
     * frontend that gets its fold regions from the backend. A section without a hunk and another node give null.
     */
    fun of(node: ASTNode): PatchFoldSummary? = when (node.elementType) {
      PatchTokenTypes.HUNK -> node.getUserData(KEY)?.takeIf { it.stamp == stampOf(node) }?.summary ?: ofHunk(node)
      PatchTokenTypes.FILE_SECTION -> ofSection(node)
      else -> null
    }

    /**
     * Counts the added and the removed lines of [hunk].
     * A [PatchTokenTypes.CHANGED_LINE] of a context hunk is removed before the `--- n ----` range line and added after it.
     */
    private fun ofHunk(hunk: ASTNode): PatchFoldSummary {
      var added = 0
      var removed = 0
      var afterRange = false
      for (child in hunk.children()) {
        when (child.elementType) {
          PatchTokenTypes.ADDED_LINE -> added++
          PatchTokenTypes.REMOVED_LINE -> removed++
          PatchTokenTypes.CHANGED_LINE -> if (afterRange) added++ else removed++
          PatchTokenTypes.HUNK_HEADER -> if (child.chars.startsWith("--- ")) afterRange = true
        }
      }
      return PatchFoldSummary(0, added, removed)
    }

    /** Returns the sum of the summaries of the hunks of [section], or null for a section without a hunk. */
    private fun ofSection(section: ASTNode): PatchFoldSummary? {
      var hunks = 0
      var added = 0
      var removed = 0
      for (child in section.getChildren(null)) {
        if (child.elementType != PatchTokenTypes.HUNK) continue
        val summary = of(child)!!
        hunks++
        added += summary.added
        removed += summary.removed
      }
      return if (hunks == 0) null else PatchFoldSummary(hunks, added, removed)
    }

    private fun stampOf(node: ASTNode): Long = node.psi?.containingFile?.modificationStamp ?: -1
  }

  private class Stamped(val stamp: Long, val summary: PatchFoldSummary)
}
