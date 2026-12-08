// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.intellij.platform.icons.design.BlendMode
import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.impl.DefaultUnitsFactory
import com.intellij.platform.icons.impl.filters.TintBlend
import com.intellij.platform.icons.impl.filters.TintColorFilter
import com.intellij.platform.icons.impl.rendering.DefaultImageModifiers
import com.intellij.platform.icons.rendering.ImageResource
import java.util.Locale
import kotlin.math.abs
import org.jetbrains.jewel.runComposeTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A Compose tint gives the color of [TintBlend] and keeps the alpha of the icon, for an SVG painter and a bitmap.
 *
 * Test artwork `icons/tintQuadrants.svg` and `.png`, 16x16: an opaque `#6C707E` top left, an opaque white top right,
 * `#6C707E` at the alpha 0.5 bottom left and a transparent bottom right.
 */
@OptIn(ExperimentalTestApi::class)
internal class IconTintTest {
    private val provider = ComposeImageResourceProvider()

    @Test
    fun `the input pixels are the pixels of the issue`() = withGraphics {
        for (path in IMAGES) {
            val pixels = paint(path, null)
            assertClose(0xFF6C707E.toInt(), pixels.argb(OPAQUE), "$path: opaque")
            assertClose(0xFFFFFFFF.toInt(), pixels.argb(WHITE), "$path: white")
            assertClose(0x806C707E.toInt(), pixels.argb(HALF), "$path: half transparent")
            assertEquals(0, pixels.argb(TRANSPARENT) ushr 24, "$path: transparent")
        }
    }

    @Test
    fun `each blend mode gives the color of the shared formula`() = withGraphics {
        for (path in IMAGES) {
            val input = paint(path, null)
            for (mode in BlendMode.entries) {
                val tinted = paint(path, TintColorFilter(TINT, mode))
                val tint = TintBlend(TINT, mode)
                for (point in listOf(OPAQUE, WHITE, HALF, TRANSPARENT)) {
                    assertClose(tint.apply(input.argb(point)), tinted.argb(point), "$path: $mode at $point")
                }
            }
        }
    }

    @Test
    fun `a transparent pixel stays transparent in each blend mode`() = withGraphics {
        for (path in IMAGES) {
            for (mode in BlendMode.entries) {
                val tinted = paint(path, TintColorFilter(TINT, mode))
                assertEquals(0, tinted.argb(TRANSPARENT) ushr 24, "$path: $mode")
            }
        }
    }

    /**
     * The disabled icons tint by black or by white with [BlendMode.Saturation]. Both give the gray of the luminosity.
     */
    @Test
    fun `a saturation tint by black or white gives a gray icon of the same shape`() = withGraphics {
        for (path in IMAGES) {
            val input = paint(path, null)
            for (color in listOf(BLACK, WHITE_TINT)) {
                val tinted = paint(path, TintColorFilter(color, BlendMode.Saturation))
                for (y in 0 until input.height) {
                    for (x in 0 until input.width) {
                        val before = input[x, y].toArgb()
                        val after = tinted[x, y].toArgb()
                        val alpha = before ushr 24
                        assertTrue(
                            abs(alpha - (after ushr 24)) <= TOLERANCE,
                            "$path: the alpha of ($x, $y) with $color",
                        )
                        if (alpha == 0) continue
                        val luminosity =
                            0.3 * (before shr 16 and 0xff) + 0.59 * (before shr 8 and 0xff) + 0.11 * (before and 0xff)
                        for (channel in listOf(16, 8, 0)) {
                            val value = after shr channel and 0xff
                            assertTrue(
                                abs(value - luminosity) <= TOLERANCE,
                                "$path: the gray of ($x, $y) with $color: $value, not $luminosity",
                            )
                        }
                    }
                }
            }
        }
    }

    /** The Compose rule registers the graphics implementation that [ImageBitmap] needs. */
    private fun withGraphics(block: () -> Unit) {
        runComposeTest({}) { runOnIdle(block) }
    }

    /**
     * Paints the image at [path] with [tint]. The tint goes to the load, as an image layer gives it, and the paint
     * takes it from the loaded image.
     */
    private fun paint(path: String, tint: TintColorFilter?): PixelMap {
        val location = PathImageResourceLocation(path, javaClass.classLoader)
        val image: ImageResource = provider.loadImage(location, DefaultImageModifiers(colorFilter = tint))
        val bitmap = ImageBitmap(SIZE, SIZE)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(SIZE.toFloat(), SIZE.toFloat())) {
            ComposeLayerPaintingContext(this).drawImage(image, width = SIZE, height = SIZE)
        }
        return bitmap.toPixelMap()
    }

    private fun PixelMap.argb(point: Point): Int = this[point.x, point.y].toArgb()

    private fun assertClose(expected: Int, actual: Int, message: String) {
        if (expected ushr 24 == 0) {
            assertEquals(0, actual ushr 24, "$message: expected transparent, got ${actual.toHex()}")
            return
        }
        val close = listOf(24, 16, 8, 0).all { abs((expected shr it and 0xff) - (actual shr it and 0xff)) <= TOLERANCE }
        assertTrue(close, "$message: expected ${expected.toHex()}, got ${actual.toHex()}")
    }

    private fun Int.toHex(): String = String.format(Locale.ROOT, "#%08X", this)

    private data class Point(val x: Int, val y: Int)

    private companion object {
        const val SIZE = 16
        const val TOLERANCE = 2
        val IMAGES = listOf("icons/tintQuadrants.svg", "icons/tintQuadrants.png")
        val TINT: Color = DefaultUnitsFactory.sRGBHex("#DB3B4B")
        val BLACK: Color = DefaultUnitsFactory.sRGB(0f, 0f, 0f, 1f)
        val WHITE_TINT: Color = DefaultUnitsFactory.sRGB(1f, 1f, 1f, 1f)
        val OPAQUE = Point(4, 4)
        val WHITE = Point(12, 4)
        val HALF = Point(4, 12)
        val TRANSPARENT = Point(12, 12)
    }
}
