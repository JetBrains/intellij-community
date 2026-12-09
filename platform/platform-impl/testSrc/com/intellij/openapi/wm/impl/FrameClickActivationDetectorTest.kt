// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class FrameClickActivationDetectorTest {
  private val detector = FrameClickActivationDetector()

  @Test
  fun `a press after the activation near the last inactive mouse position is the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(101, 199)
    assertThat(detector.wasJustActivatedByClick).isTrue()
  }

  @Test
  fun `a press far from the last inactive mouse position is not the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(300, 400)
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }

  @Test
  fun `the press can be at most 3 pixels from the last inactive mouse position`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(103, 197)
    assertThat(detector.wasJustActivatedByClick).isTrue()

    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(104, 200)
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }

  @Test
  fun `only the first press after the activation can be the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(100, 200)
    detector.mousePressed(100, 200)
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }
}
