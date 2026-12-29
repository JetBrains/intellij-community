// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.caret.blink

import com.intellij.openapi.editor.impl.caret.model.CaretEasing
import com.intellij.openapi.editor.impl.caret.model.CaretFrameInterval
import com.intellij.openapi.editor.impl.caret.model.CaretSettings
import com.intellij.openapi.editor.impl.caret.model.CaretTick
import com.intellij.openapi.editor.impl.view.animation.AnimationClock
import com.intellij.openapi.editor.impl.view.animation.AnimationTimeMark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class CaretBlinkTimeoutTest {
  private val start: AnimationTimeMark = AnimationClock.now()

  @Test
  fun `smooth blink rests fully opaque after the timeout`() = assertRests(smooth = true)

  @Test
  fun `plain blink rests fully opaque after the timeout`() = assertRests(smooth = false)

  @Test
  fun `blink never rests without a timeout`() {
    for (smooth in listOf(true, false)) {
      val run = run(settings(smooth, Duration.INFINITE), until = 60.seconds)
      assertFalse(run.machine.isResting())
      assertTrue(run.sawTransparent)
    }
  }

  @Test
  fun `activity wakes a resting caret`() {
    for (smooth in listOf(true, false)) {
      val settings = settings(smooth, 10.seconds)
      val resting = run(settings, until = 60.seconds)
      assertTrue(resting.machine.isResting())
      val (awake, step) = resting.machine.advance(tick(settings, resting.at, quiet = Duration.ZERO), true)
      assertFalse(awake.isResting())
      assertEquals(1.0f, step.opacity)
      assertTrue(step.nextDelay < 1.seconds)
      val again = run(settings, until = 5.seconds, machine = awake, from = resting.at)
      assertTrue(again.sawTransparent, "the caret has to blink again after activity")
    }
  }

  @Test
  fun `stopping the blink wins over resting`() {
    val resting = run(settings(true, 10.seconds), until = 60.seconds).machine
    assertFalse(resting.stop().isResting())
  }

  private fun assertRests(smooth: Boolean) {
    val run = run(settings(smooth, 10.seconds), until = 60.seconds)
    assertTrue(run.machine.isResting())
    assertTrue(run.sawTransparent, "the caret has to blink before it rests")
    assertEquals(1.0f, run.lastStep.opacity)
    assertEquals(Duration.INFINITE, run.lastStep.nextDelay)
    val restedAfter = run.at - start
    assertTrue(restedAfter in 10.seconds..13.seconds, "rested after $restedAfter")
  }

  private class Run(val machine: CaretBlinkMachine, val lastStep: CaretBlinkStep, val at: AnimationTimeMark, val sawTransparent: Boolean)

  /** Advances like the animation loop does: only when the previous step asked for it, and never again once idle. */
  private fun run(
    settings: CaretSettings,
    until: Duration,
    machine: CaretBlinkMachine = CaretBlinkMachine.DORMANT.start(),
    from: AnimationTimeMark = start,
  ): Run {
    var current = machine
    var elapsed = Duration.ZERO
    var sawTransparent = false
    while (true) {
      val (next, step) = current.advance(tick(settings, from + elapsed, quiet = elapsed), true)
      current = next
      sawTransparent = sawTransparent || step.opacity == 0.0f
      if (step.nextDelay == Duration.INFINITE || elapsed + step.nextDelay > until) {
        return Run(current, step, from + elapsed, sawTransparent)
      }
      elapsed += step.nextDelay
    }
  }

  private fun tick(settings: CaretSettings, now: AnimationTimeMark, quiet: Duration): CaretTick {
    return CaretTick(now = now, frameDuration = CaretFrameInterval.BLINK, settings = settings, elapsedQuietTime = quiet)
  }

  private fun settings(smooth: Boolean, timeout: Duration): CaretSettings = CaretSettings(
    blinkPeriod = 500.milliseconds,
    isBlinking = true,
    blinksSmoothly = smooth,
    easing = CaretEasing.SNAPPY,
    moveDuration = 100.milliseconds,
    blinkTimeout = timeout,
  )
}
