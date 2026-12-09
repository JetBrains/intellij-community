// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

internal class FrameClickActivationDetectorTest {
  private val timeSource = TestTimeSource()
  private val detector = FrameClickActivationDetector(timeSource)

  @Test
  fun `a press after the activation near the last inactive mouse position is the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(101, 199, isFrameActive = true)
    assertThat(detector.wasJustActivatedByClick).isTrue()
  }

  @Test
  fun `a press before the activation is the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.mousePressed(100, 200, isFrameActive = false)
    assertThat(detector.wasJustActivatedByClick).isTrue()

    timeSource += 5.milliseconds
    detector.frameActivated()
    assertThat(detector.wasJustActivatedByClick).isTrue()
  }

  @Test
  fun `a press far from the last inactive mouse position is not the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(300, 400, isFrameActive = true)
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }

  @Test
  fun `the press can be at most 3 pixels from the last inactive mouse position`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(103, 197, isFrameActive = true)
    assertThat(detector.wasJustActivatedByClick).isTrue()

    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(104, 200, isFrameActive = true)
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }

  @Test
  fun `only the first press after the activation can be the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(100, 200, isFrameActive = true)
    detector.mousePressed(100, 200, isFrameActive = true)
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }

  @Test
  fun `after a press before the activation, the next press at the same position is not the activating click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.mousePressed(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(100, 200, isFrameActive = true)
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }

  @Test
  fun `an activation without a press resets the value of an earlier click`() {
    detector.mouseMoved(100, 200, isFrameActive = false)
    detector.frameActivated()
    detector.mousePressed(100, 200, isFrameActive = true)
    assertThat(detector.wasJustActivatedByClick).isTrue()

    detector.frameActivated()
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }

  @Test
  fun `a press before the activation expires if the activation comes too late`() {
    detector.mousePressed(100, 200, isFrameActive = false)
    timeSource += 2.seconds
    detector.frameActivated()
    assertThat(detector.wasJustActivatedByClick).isFalse()
  }
}
