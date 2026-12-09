// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.skeleton.rendering

import java.util.concurrent.atomic.AtomicLong

/**
 * The fade-in of one or more skeletons. The blocks reach full contrast [fadeInMs] after the start.
 *
 * A skeleton that replaces another skeleton takes the fade-in of that skeleton.
 * The new skeleton starts at the time of the last frame of the fade-in, so the contrast and the pulse phase continue without a jump.
 *
 * Any thread can call it.
 */
internal class EditorSkeletonFadeIn(val fadeInMs: Long) {
  private val lastFrameElapsedMs = AtomicLong(0)

  /**
   * Returns the time of the last frame since the start of the fade-in, or 0 before the first frame.
   */
  fun lastFrameElapsedMs(): Long = lastFrameElapsedMs.get()

  /**
   * Records a frame of a skeleton at [elapsedMs] since the start of the fade-in. An earlier frame does not move the time back.
   */
  fun recordFrame(elapsedMs: Long) {
    lastFrameElapsedMs.accumulateAndGet(elapsedMs, Math::max)
  }
}
