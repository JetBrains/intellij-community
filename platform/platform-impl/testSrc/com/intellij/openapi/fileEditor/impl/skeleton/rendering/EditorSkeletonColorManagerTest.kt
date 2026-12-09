// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("UseJBColor")

package com.intellij.openapi.fileEditor.impl.skeleton.rendering

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color

internal class EditorSkeletonColorManagerTest {
  @Test
  fun `the first frame starts the fade at the background`() {
    val manager = manager(DARK_BACKGROUND)
    assertThat(manager.colorsAt(5_000)).isEqualTo(SkeletonFrameColor(DARK_BACKGROUND, DARK_BACKGROUND))
  }

  @Test
  fun `the fade counts from the first frame`() {
    val manager = manager(DARK_BACKGROUND)
    manager.colorsAt(10_000)
    val halfway = manager.colorsAt(10_000 + FADE_IN_MS / 2).blocks
    assertThat(halfway).isNotEqualTo(DARK_BACKGROUND).isNotEqualTo(DARK_FULL_CONTRAST)
    assertThat(manager.colorsAt(10_000 + FADE_IN_MS).blocks).isEqualTo(DARK_FULL_CONTRAST)
  }

  @Test
  fun `a new background changes the next frame`() {
    val manager = manager(DARK_BACKGROUND)
    manager.colorsAt(0)
    manager.setBackground(Color.WHITE)
    assertThat(manager.colorsAt(FADE_IN_MS)).isEqualTo(SkeletonFrameColor(Color.WHITE, Color(0xD4D4D4)))
  }

  @Test
  fun `the background of a frame is a copy of the given color`() {
    val manager = manager(DynamicColor(0x1E1F22))
    val background = manager.colorsAt(0).background
    assertThat(background.javaClass).isEqualTo(Color::class.java)
    assertThat(background).isEqualTo(DARK_BACKGROUND)
  }

  @Test
  fun `a skeleton that continues a fade-in starts at the last frame of the first skeleton`() {
    val fadeIn = EditorSkeletonFadeIn(SHARED_FADE_IN_MS)
    val first = manager(DARK_BACKGROUND, fadeIn)
    first.colorsAt(50_000)
    val lastFrame = first.colorsAt(50_500)

    val second = manager(DARK_BACKGROUND)
    second.continueFadeIn(fadeIn)

    // the renderer of the second skeleton has a clock of its own
    assertThat(second.colorsAt(7_000)).isEqualTo(lastFrame)
    assertThat(second.colorsAt(7_300)).isEqualTo(first.colorsAt(50_800))
    assertThat(lastFrame.blocks).isNotEqualTo(DARK_BACKGROUND)
  }

  @Test
  fun `a continued fade-in follows the frames and not the time that a renderer clock skipped`() {
    val fadeIn = EditorSkeletonFadeIn(SHARED_FADE_IN_MS)
    val first = manager(DARK_BACKGROUND, fadeIn)
    first.colorsAt(0)
    // a busy EDT makes the clock of the first renderer skip time, so its last frame is at 200 ms
    val lastFrame = first.colorsAt(200)

    val second = manager(DARK_BACKGROUND)
    second.continueFadeIn(fadeIn)

    assertThat(second.colorsAt(90_000)).isEqualTo(lastFrame)
  }

  @Test
  fun `a continued fade-in keeps its own duration`() {
    val fadeIn = EditorSkeletonFadeIn(SHARED_FADE_IN_MS)
    val manager = manager(DARK_BACKGROUND)
    manager.continueFadeIn(fadeIn)
    manager.colorsAt(0)
    assertThat(manager.colorsAt(FADE_IN_MS).blocks).isNotEqualTo(DARK_FULL_CONTRAST)
    assertThat(manager.colorsAt(SHARED_FADE_IN_MS).blocks).isEqualTo(DARK_FULL_CONTRAST)
  }

  @Test
  fun `a fade-in given after the first frame changes nothing`() {
    val fadeIn = EditorSkeletonFadeIn(SHARED_FADE_IN_MS)
    fadeIn.recordFrame(1_000)
    val manager = manager(DARK_BACKGROUND)
    val reference = manager(DARK_BACKGROUND)
    manager.colorsAt(0)
    reference.colorsAt(0)
    manager.continueFadeIn(fadeIn)
    assertThat(manager.colorsAt(FADE_IN_MS / 2)).isEqualTo(reference.colorsAt(FADE_IN_MS / 2))
  }

  private fun manager(background: Color, fadeIn: EditorSkeletonFadeIn = EditorSkeletonFadeIn(FADE_IN_MS)): EditorSkeletonColorManager {
    return EditorSkeletonColorManager(
      background = background,
      fadeIn = fadeIn,
      pulseEnabled = false,
      pulseDurationMs = 1500,
    )
  }

  private class DynamicColor(rgb: Int) : Color(rgb)
}

private const val FADE_IN_MS = 1000L
private const val SHARED_FADE_IN_MS = 1500L
private val DARK_BACKGROUND = Color(0x1E1F22)
private val DARK_FULL_CONTRAST = Color(0x3E3F43)
