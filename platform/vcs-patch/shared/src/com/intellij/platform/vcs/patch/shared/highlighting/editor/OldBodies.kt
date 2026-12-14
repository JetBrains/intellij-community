// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.event.DocumentEvent

/** Finds the old body segment that can give its pieces to a new body. The caller compares the body text. */
internal interface OldBodies {
  /** The number of old segments that the calls of [find] visited. */
  val visitedSegments: Int

  /** Returns the old body segment with [key] for the new body from [start] to [end], or null. */
  fun find(key: SectionKey, start: Int, end: Int): Segment?
}

/** Finds an old body by its key, in a map of all old bodies. The map is built at the first call. */
internal class OldBodiesByKey(private val segments: List<Segment>) : OldBodies {
  override var visitedSegments: Int = 0
    private set

  private var memo: Map<SectionKey, Segment>? = null

  override fun find(key: SectionKey, start: Int, end: Int): Segment? {
    val memo = memo ?: HashMap<SectionKey, Segment>().also { memo ->
      for (segment in segments) {
        visitedSegments++
        memo[segment.key ?: continue] = segment
      }
      this.memo = memo
    }
    return memo[key]
  }
}

/**
 * Finds an old body at the start that the [change] shifts the new body from.
 * A body that overlaps the changed range has no old body.
 * The calls come in the order of the start, so a cursor visits each old segment from [from] once.
 */
internal class OldBodiesByPosition(private val segments: List<Segment>, from: Int, change: DocumentEvent) : OldBodies {
  override var visitedSegments: Int = 0
    private set

  private var index = from
  private val changeStart = change.offset
  private val newChangeEnd = change.offset + change.newLength
  private val delta = change.newLength - change.oldLength

  override fun find(key: SectionKey, start: Int, end: Int): Segment? {
    val oldStart = when {
      end <= changeStart -> start
      start >= newChangeEnd -> start - delta
      else -> return null
    }
    while (index < segments.size && segments[index].start < oldStart) {
      visitedSegments++
      index++
    }
    val segment = segments.getOrNull(index) ?: return null
    visitedSegments++
    return segment.takeIf { it.start == oldStart && it.key == key }
  }
}
