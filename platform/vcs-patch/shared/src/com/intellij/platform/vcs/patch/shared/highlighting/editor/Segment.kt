// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.platform.vcs.patch.shared.highlighting.hunk.Piece
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.firstIndexStartingAtOrAfter
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.lastIndexStartingAtOrBefore
import com.intellij.psi.tree.IElementType

/**
 * A part of the text with its pieces relative to [start].
 * [state] and [tokenType] are the walker state and the first token type at [start].
 * The body of a hunk section has the memo [key] of the section, and another segment has none.
 */
internal class Segment(
  val start: Int,
  val pieces: List<Piece>,
  val state: WalkerState,
  val tokenType: IElementType?,
  val key: SectionKey?,
) {
  fun shifted(delta: Int): Segment = if (delta == 0) this else Segment(start + delta, pieces, state, tokenType, key)

  companion object {
    /** Returns the index of the last segment that starts at or before [offset], or 0. */
    fun indexAt(segments: List<Segment>, offset: Int): Int = segments.lastIndexStartingAtOrBefore(offset) { it.start }

    /** Returns the index of the first segment that starts at or after [offset], or the segment count. */
    fun firstIndexFrom(segments: List<Segment>, offset: Int): Int = segments.firstIndexStartingAtOrAfter(offset) { it.start }
  }
}
