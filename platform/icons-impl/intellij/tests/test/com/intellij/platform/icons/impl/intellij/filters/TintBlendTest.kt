// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.filters

import com.intellij.platform.icons.design.BlendMode
import com.intellij.platform.icons.impl.DefaultUnitsFactory
import com.intellij.platform.icons.impl.filters.TintBlend
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * [TintBlend] gives the expected pixel for each gray pixel and each gray tint.
 *
 * The float luminosity of some 8-bit grays, for example `#1D1D1D`, is 1 ULP above the channel. Then ClipColor divided
 * 0 by 0, and the pixel conversion threw.
 *
 * For a gray pixel `b` and a gray tint `s`, the W3C blend functions give: `Multiply` gives `b * s`, `Luminosity` gives
 * `s`, and `Hue`, `Saturation` and `Color` give `b`. The tint alpha mixes that result with the pixel, and the pixel
 * keeps its alpha. `SrcIn` gives `s` with the pixel alpha times the tint alpha.
 */
class TintBlendTest {
  @Test
  fun `each gray tint of each gray pixel gives the expected pixel in each blend mode`() {
    for (tintAlpha in listOf(1f, 0.5f, 0f)) {
      for (tintGray in 0..255) {
        val tintLevel = tintGray / 255f
        val tint = DefaultUnitsFactory.sRGB(tintLevel, tintLevel, tintLevel, tintAlpha)
        for (mode in BlendMode.entries) {
          val blend = TintBlend(tint, mode)
          for (pixelGray in 0..255) {
            val pixel = (0xFF shl 24) or (pixelGray shl 16) or (pixelGray shl 8) or pixelGray
            val result = try {
              blend.apply(pixel)
            }
            catch (e: IllegalArgumentException) {
              fail("$mode with the tint $tintGray at the alpha $tintAlpha threw for the pixel $pixelGray", e)
            }
            val (expectedGray, expectedAlpha) = expected(mode, pixelGray / 255f, tintLevel, tintAlpha)
            val alpha = result ushr 24 and 0xFF
            val channels = listOf(result shr 16 and 0xFF, result shr 8 and 0xFF, result and 0xFF)
            // a transparent result has no color
            val wrongColor = expectedAlpha > 0 && channels.any { abs(it - expectedGray) > 1 }
            if (abs(alpha - expectedAlpha) > 1 || wrongColor) {
              fail<Unit>("$mode with the tint $tintGray at the alpha $tintAlpha gave ${Integer.toHexString(result)} " +
                         "for the pixel $pixelGray, expected the gray $expectedGray at the alpha $expectedAlpha")
            }
          }
        }
      }
    }
  }

  /** The expected gray channel and alpha, in 0..255, for an opaque gray pixel [b] and a gray tint [s] at [tintAlpha]. */
  private fun expected(mode: BlendMode, b: Float, s: Float, tintAlpha: Float): Pair<Int, Int> {
    if (mode == BlendMode.SrcIn) return (s * 255).roundToInt() to (tintAlpha * 255).roundToInt()
    val blended = when (mode) {
      BlendMode.Multiply -> b * s
      BlendMode.Luminosity -> s
      BlendMode.Hue, BlendMode.Saturation, BlendMode.Color -> b
      BlendMode.SrcIn -> error("handled above")
    }
    return (((1 - tintAlpha) * b + tintAlpha * blended) * 255).roundToInt() to 255
  }
}
