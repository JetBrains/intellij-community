// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.psi.tree.IElementType

/** The old segments after a change, with their starts shifted by [delta]. */
internal class Tail(private val segments: List<Segment>, changeEnd: Int, private val delta: Int) {
  private var index = Segment.firstIndexFrom(segments, changeEnd)

  /**
   * Returns the index of the old segment that converges with a new segment at [start], or -1.
   * The calls come in the order of [start].
   */
  fun convergedAt(start: Int, state: WalkerState, tokenType: IElementType): Int {
    while (index < segments.size && segments[index].start + delta < start) index++
    val segment = segments.getOrNull(index) ?: return -1
    return if (segment.start + delta == start && segment.tokenType == tokenType && segment.state == state) index else -1
  }
}
