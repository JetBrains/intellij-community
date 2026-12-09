// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import kotlin.math.abs

/**
 * Detects whether a frame was activated by a mouse click.
 *
 * When the frame is activated, it's impossible to tell the reason,
 * as the JRE doesn't report it, and if the frame was activated by a mouse click,
 * the mouse-pressed event may not even be in the queue yet.
 *
 * Therefore, we detect it using heuristics: we record the mouse coordinates
 * when the frame is inactive and then compare them with the mouse coordinates
 * when the first mouse-pressed event arrives after frame activation.
 * If the coordinates are close enough, the click is likely to be the cause of the activation.
 *
 * This heuristic doesn't work in the case when the user alt-tabs into the frame
 * and then clicks the mouse without moving it much.
 * But it's a highly unlikely sequence of events, and we're willing to accept false positives in such cases.
 *
 * Call the methods on the EDT, in the order of the events.
 */
internal class FrameClickActivationDetector {
  /**
   * Whether the last mouse press activated the frame.
   *
   * The value stays until the next press.
   */
  var wasJustActivatedByClick: Boolean = false
    private set

  private var lastInactiveMouseX: Int = 0
  private var lastInactiveMouseY: Int = 0
  private var mouseNotPressedYetSinceLastActivation: Boolean = false

  fun mouseMoved(xOnScreen: Int, yOnScreen: Int, isFrameActive: Boolean) {
    if (!isFrameActive) {
      lastInactiveMouseX = xOnScreen
      lastInactiveMouseY = yOnScreen
    }
  }

  fun frameActivated() {
    mouseNotPressedYetSinceLastActivation = true
  }

  fun mousePressed(xOnScreen: Int, yOnScreen: Int) {
    wasJustActivatedByClick = mouseNotPressedYetSinceLastActivation &&
                              isClose(xOnScreen, yOnScreen, lastInactiveMouseX, lastInactiveMouseY)
    mouseNotPressedYetSinceLastActivation = false
  }
}

private fun isClose(x1: Int, y1: Int, x2: Int, y2: Int): Boolean {
  val threshold = 3
  return abs(x1 - x2) <= threshold && abs(y1 - y2) <= threshold
}
