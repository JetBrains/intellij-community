// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.skeleton.rendering

import java.awt.Color
import java.util.concurrent.atomic.AtomicReference

/**
 * Gives the colors of the skeleton frames on [background]. Any thread can call it.
 *
 * The frames follow [fadeIn]: the blocks fade in over its duration, then they pulse with the period [pulseDurationMs].
 * The first call of [colorsAt] places the timeline on the clock of the renderer, at the time of the last frame of [fadeIn].
 * When no skeleton showed a frame of [fadeIn] yet, the blocks of the first frame have the color of the background.
 * The manager keeps a copy of each background color, so a later change of a dynamic color does not reach the frames.
 */
internal class EditorSkeletonColorManager(
  background: Color,
  fadeIn: EditorSkeletonFadeIn,
  private val pulseEnabled: Boolean,
  private val pulseDurationMs: Long,
) {
  private val fadeIn = AtomicReference(fadeIn)
  private val background = AtomicReference(copyOf(background))
  private val palette = AtomicReference(EditorSkeletonPalette(this.background.get()))
  private val origin = AtomicReference<Origin?>(null)

  /**
   * Sets the background of the next frames.
   */
  fun setBackground(background: Color) {
    this.background.set(copyOf(background))
  }

  /**
   * Makes the frames follow [fadeIn], so they continue the contrast and the pulse of the skeletons that share it.
   * The call has an effect only before the first call of [colorsAt].
   */
  fun continueFadeIn(fadeIn: EditorSkeletonFadeIn) {
    this.fadeIn.set(fadeIn)
  }

  /**
   * Returns the colors of the frame at [timeMs], and records the frame in the fade-in that the frames follow.
   */
  fun colorsAt(timeMs: Long): SkeletonFrameColor {
    val background = background.get()
    val palette = palette.updateAndGet {
      if (it.background == background) it else EditorSkeletonPalette(background)
    }
    val origin = origin.get() ?: placeOrigin(timeMs)
    val elapsedMs = timeMs - origin.timeMs
    origin.fadeIn.recordFrame(elapsedMs)
    if (elapsedMs <= 0) {
      return SkeletonFrameColor(background, background)
    }
    return SkeletonFrameColor(background, palette.blocksColor(origin.timeline.stateAt(elapsedMs)))
  }

  private fun placeOrigin(timeMs: Long): Origin {
    val fadeIn = fadeIn.get()
    val candidate = Origin(
      timeMs = timeMs - fadeIn.lastFrameElapsedMs(),
      fadeIn = fadeIn,
      timeline = EditorSkeletonTimeline(fadeInMs = fadeIn.fadeInMs, pulseEnabled = pulseEnabled, pulseDurationMs = pulseDurationMs),
    )
    return if (origin.compareAndSet(null, candidate)) candidate else origin.get()!!
  }

  @Suppress("UseJBColor")
  private fun copyOf(color: Color): Color {
    return Color(color.rgb, true)
  }

  /**
   * The start of [fadeIn] at [timeMs] on the clock of the renderer, with the [timeline] of its duration.
   */
  private class Origin(val timeMs: Long, val fadeIn: EditorSkeletonFadeIn, val timeline: EditorSkeletonTimeline)
}
