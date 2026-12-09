// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Detects whether a frame was activated by a mouse click.
 *
 * The JRE does not report the cause of an activation, so this class uses heuristics.
 * A click into an inactive frame sends the activation and the mouse press in either order:
 * - If the press comes first, the frame is still inactive at the press. Then the press is the activating click.
 * - If the activation comes first, the class cannot know at the activation whether a press follows.
 *   So the class compares the first press after the activation with the last mouse position of the inactive frame.
 *   If the two positions are close, the press is probably the activating click.
 *
 * The order depends on the platform, the window manager and the timing.
 *
 * The heuristic gives a false positive when the user activates the frame with Alt+Tab
 * and then clicks without much mouse movement.
 * This sequence is unlikely, so the class accepts the false positive.
 *
 * Call the methods on the EDT, in the order of the events.
 */
internal class FrameClickActivationDetector(private val timeSource: TimeSource = TimeSource.Monotonic) {
  /**
   * Whether the last mouse press activated the frame.
   *
   * The value stays until the next press, or until an activation without a press before it.
   */
  var wasJustActivatedByClick: Boolean = false
    private set

  private var lastInactiveMouseX: Int = 0
  private var lastInactiveMouseY: Int = 0
  private var mouseNotPressedYetSinceLastActivation: Boolean = false
  private var pressBeforeActivation: TimeMark? = null

  fun mouseMoved(xOnScreen: Int, yOnScreen: Int, isFrameActive: Boolean) {
    if (!isFrameActive) {
      lastInactiveMouseX = xOnScreen
      lastInactiveMouseY = yOnScreen
    }
  }

  fun frameActivated() {
    val pressCameFirst = pressBeforeActivation?.let { it.elapsedNow() < PRESS_BEFORE_ACTIVATION_TIMEOUT } == true
    pressBeforeActivation = null
    if (pressCameFirst) {
      // The press already set wasJustActivatedByClick, and the next press is not the activating click.
      return
    }
    wasJustActivatedByClick = false
    mouseNotPressedYetSinceLastActivation = true
  }

  fun mousePressed(xOnScreen: Int, yOnScreen: Int, isFrameActive: Boolean) {
    if (isFrameActive) {
      wasJustActivatedByClick = mouseNotPressedYetSinceLastActivation &&
                                isClose(xOnScreen, yOnScreen, lastInactiveMouseX, lastInactiveMouseY)
      pressBeforeActivation = null
    }
    else {
      wasJustActivatedByClick = true
      pressBeforeActivation = timeSource.markNow()
    }
    mouseNotPressedYetSinceLastActivation = false
  }
}

/**
 * The time after which a press on an inactive frame expires.
 *
 * An activation does not always follow such a press.
 * The expiry prevents a later activation with the keyboard from counting as a click.
 */
private val PRESS_BEFORE_ACTIVATION_TIMEOUT = 1.seconds

private fun isClose(x1: Int, y1: Int, x2: Int, y2: Int): Boolean {
  val threshold = 3
  return abs(x1 - x2) <= threshold && abs(y1 - y2) <= threshold
}
