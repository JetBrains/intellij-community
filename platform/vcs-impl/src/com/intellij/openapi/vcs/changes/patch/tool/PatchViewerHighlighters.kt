// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.diff.util.Side
import com.intellij.openapi.diff.impl.patch.FilePatch
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.platform.vcs.patch.shared.highlighting.viewer.PatchViewerHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.viewer.PatchViewerHighlighter.Companion.viewerFileName
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus

/** Creates the [PatchViewerHighlighter] of each editor of the patch diff viewers. */
@ApiStatus.Internal
object PatchViewerHighlighters {
  /**
   * Creates the highlighter of the unified viewer.
   * The kinds of the lines come from the hunks and the separators of [state].
   */
  fun createUnifiedViewerHighlighter(
    project: Project?,
    scheme: EditorColorsScheme,
    patch: FilePatch,
    state: PatchChangeBuilder.PatchState,
    cs: CoroutineScope,
  ): PatchViewerHighlighter {
    val kinds = Array<HunkLineKind?>(StringUtil.countNewLines(state.patchContent) + 1) { HunkLineKind.CONTEXT }
    for (hunk in state.hunks) {
      for (line in hunk.patchDeletionRange.start until hunk.patchDeletionRange.end) kinds[line] = HunkLineKind.REMOVED
      for (line in hunk.patchInsertionRange.start until hunk.patchInsertionRange.end) kinds[line] = HunkLineKind.ADDED
    }
    val separatorLines = state.separatorLines
    for (index in separatorLines.indices) kinds[separatorLines.getInt(index)] = null
    val lineKindAt = { line: Int -> kinds.getOrNull(line) }
    return PatchViewerHighlighter(project, scheme, viewerFileName(patch, Side.RIGHT), lineKindAt, unified = true, cs)
  }

  /**
   * Creates the highlighter of the editor on [side] of the side-by-side viewer.
   * The separators come from [state], and each other line is a context line of a one-side section.
   */
  fun createSideBySideViewerHighlighter(
    project: Project?,
    scheme: EditorColorsScheme,
    patch: FilePatch,
    state: SideBySidePatchChangeBuilder.SideBySidePatchState,
    side: Side,
    cs: CoroutineScope,
  ): PatchViewerHighlighter {
    val content = side.select(state.patchContent1, state.patchContent2)
    val separatorLines = side.select(state.separatorLines1, state.separatorLines2)
    val separators = BooleanArray(StringUtil.countNewLines(content) + 1)
    for (index in separatorLines.indices) separators[separatorLines.getInt(index)] = true
    val lineKindAt = { line: Int -> if (separators.getOrElse(line) { false }) null else HunkLineKind.CONTEXT }
    return PatchViewerHighlighter(project, scheme, viewerFileName(patch, side), lineKindAt, unified = false, cs)
  }
}
