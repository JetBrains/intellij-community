// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.filters

import com.intellij.platform.icons.design.BlendMode
import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.design.SRGBColor
import org.jetbrains.annotations.ApiStatus
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The tint of one pixel by [color] with [blendMode]. It is the single definition of the tint for all frontends.
 *
 * The color of the result is the blend function B(Cb, Cs) of W3C "Compositing and Blending Level 1", mixed with the
 * pixel color by the tint alpha. Cb is the pixel color (the backdrop) and Cs is the tint color (the source).
 * The color of the result does not depend on the pixel alpha.
 *
 * The result keeps the alpha of the pixel, so a transparent pixel stays transparent. [BlendMode.SrcIn] is different:
 * its color is the tint color, and its alpha is the pixel alpha times the tint alpha.
 */
@ApiStatus.Internal
class TintBlend(color: Color, private val blendMode: BlendMode) {
    private val tint = color as? SRGBColor ?: error("Unsupported tint color: $color")
    private val source = floatArrayOf(tint.red, tint.green, tint.blue)

    /** The tint of [argb], a pixel with straight (not premultiplied) alpha. The result has straight alpha too. */
    fun apply(argb: Int): Int {
        val alpha = argb ushr 24
        if (alpha == 0) return argb
        return when (blendMode) {
            BlendMode.SrcIn -> toArgb(source, alpha * tint.alpha)
            BlendMode.Hue,
            BlendMode.Saturation,
            BlendMode.Luminosity,
            BlendMode.Color,
            BlendMode.Multiply -> {
                val backdrop = floatArrayOf(
                    (argb shr 16 and 0xff) / 255f,
                    (argb shr 8 and 0xff) / 255f,
                    (argb and 0xff) / 255f,
                )
                val blended = blend(backdrop, source, blendMode)
                val result = FloatArray(3) { (1 - tint.alpha) * backdrop[it] + tint.alpha * blended[it] }
                toArgb(result, alpha.toFloat())
            }
        }
    }
}

/**
 * The blend function B([backdrop], [source]) of W3C "Compositing and Blending Level 1" for [mode]. Both colors are
 * opaque RGB triples in 0..1. [BlendMode.SrcIn] is no blend function, so it gives [source].
 */
private fun blend(backdrop: FloatArray, source: FloatArray, mode: BlendMode): FloatArray =
    when (mode) {
        BlendMode.SrcIn -> source.copyOf()
        BlendMode.Multiply -> FloatArray(3) { backdrop[it] * source[it] }
        BlendMode.Hue -> setLum(setSat(source, sat(backdrop)), lum(backdrop))
        BlendMode.Saturation -> setLum(setSat(backdrop, sat(source)), lum(backdrop))
        BlendMode.Color -> setLum(source, lum(backdrop))
        BlendMode.Luminosity -> setLum(backdrop, lum(source))
    }

private fun toArgb(rgb: FloatArray, alpha: Float): Int {
    fun channel(value: Float): Int = (value * 255f).roundToInt().coerceIn(0, 255)
    val a = alpha.roundToInt().coerceIn(0, 255)
    return (a shl 24) or (channel(rgb[0]) shl 16) or (channel(rgb[1]) shl 8) or channel(rgb[2])
}

private fun lum(c: FloatArray): Float = 0.3f * c[0] + 0.59f * c[1] + 0.11f * c[2]

/**
 * ClipColor of W3C "Compositing and Blending Level 1". The float luminosity of a gray can differ from its channels by
 * 1 ULP. Then the luminosity can be the minimum below 0 or the maximum above 1, and the formula divides 0 by 0. In this
 * case, the result is the gray of the luminosity.
 */
private fun clipColor(c: FloatArray): FloatArray {
    val l = lum(c)
    val n = min(c[0], min(c[1], c[2]))
    val x = max(c[0], max(c[1], c[2]))
    var result = c
    if (n < 0f) {
        val d = l - n
        result = if (d > 0f) FloatArray(3) { l + (result[it] - l) * l / d } else FloatArray(3) { l }
    }
    if (x > 1f) {
        val d = x - l
        result = if (d > 0f) FloatArray(3) { l + (result[it] - l) * (1f - l) / d } else FloatArray(3) { l }
    }
    return result
}

private fun setLum(c: FloatArray, l: Float): FloatArray {
    val d = l - lum(c)
    return clipColor(FloatArray(3) { c[it] + d })
}

private fun sat(c: FloatArray): Float = max(c[0], max(c[1], c[2])) - min(c[0], min(c[1], c[2]))

private fun setSat(c: FloatArray, s: Float): FloatArray {
    val order = c.indices.sortedBy { c[it] }
    val (minIndex, midIndex, maxIndex) = order
    val result = FloatArray(3)
    if (c[maxIndex] > c[minIndex]) {
        result[midIndex] = (c[midIndex] - c[minIndex]) * s / (c[maxIndex] - c[minIndex])
        result[maxIndex] = s
    }
    return result
}
