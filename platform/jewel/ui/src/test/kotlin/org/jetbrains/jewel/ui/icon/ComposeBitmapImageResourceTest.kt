// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.intellij.platform.icons.impl.rendering.CachedGPUImageResourceHolder
import com.intellij.platform.icons.rendering.BitmapImageResource
import com.intellij.platform.icons.rendering.Bounds
import com.intellij.platform.icons.rendering.EmptyBitmapImageResource
import com.intellij.platform.icons.rendering.PaintedSize
import com.intellij.platform.icons.rendering.RescalableImageResource
import com.intellij.platform.icons.scale.IconScale
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Compose bitmap of a rescalable image uses its last bitmap again only when the pixels stay correct. */
internal class ComposeBitmapImageResourceTest {
    /**
     * An image can be empty for one paint, for example before its resource loads. Its bitmap has 0x0 pixels. The next
     * paint does not copy the image into that bitmap, but rasterizes it into a new bitmap.
     */
    @Test
    fun `an empty image is rasterized into a new bitmap at the next paint`() {
        val image = ScriptedImage(Bounds(0, 0, 4, 4), EmptyBitmapImageResource, SolidBitmap(4, 4))

        image.composeBitmap(1f, SCALE)
        image.composeBitmap(1f, SCALE)
        val third = image.composeBitmap(1f, SCALE)

        assertEquals("the pixels of the bitmap", 4 to 4, third.imageBitmap.width to third.imageBitmap.height)
        assertEquals("the pixel (0, 0)", RED.toArgb(), third.imageBitmap.toPixelMap()[0, 0].toArgb())
    }

    /**
     * An image can be empty for one paint that reuses the last bitmap, for example after a change of the painted size.
     * The empty image is not cached, so the next paint copies the image into the bitmap.
     */
    @Test
    fun `an empty image in a reused bitmap is rasterized again at the next paint`() {
        val image =
            ScriptedImage(Bounds(0, 0, 4, 4), SolidBitmap(4, 4, BLUE), EmptyBitmapImageResource, SolidBitmap(4, 4))

        image.composeBitmap(1f, SCALE, PaintedSize(4.0, 4.0))
        image.composeBitmap(1f, SCALE, PaintedSize(5.0, 5.0))
        val third = image.composeBitmap(1f, SCALE, PaintedSize(5.0, 5.0))

        assertEquals("the pixel (0, 0)", RED.toArgb(), third.imageBitmap.toPixelMap()[0, 0].toArgb())
    }

    /**
     * A smaller image is copied into the larger bitmap of the last paint. The pixels of the bitmap outside the image
     * are transparent. The image does not wrap a row into them.
     */
    @Test
    fun `a smaller image leaves the rest of the bitmap transparent`() {
        val image = ScriptedImage(Bounds(0, 0, 4, 4), SolidBitmap(4, 4), SolidBitmap(2, 2))

        image.composeBitmap(1f, SCALE)
        image.expected = Bounds(0, 0, 2, 2)
        val second = image.composeBitmap(1f, SCALE)

        val pixels = second.imageBitmap.toPixelMap()
        assertEquals("the pixels of the bitmap", 4 to 4, pixels.width to pixels.height)
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val expected = if (x < 2 && y < 2) RED else Color.Transparent
                assertEquals("the pixel ($x, $y)", expected.toArgb(), pixels[x, y].toArgb())
            }
        }
    }

    /** A rescalable image with the [expected] pixels that gives [bitmaps] in turn, and then the last one. */
    private class ScriptedImage(var expected: Bounds, private vararg val bitmaps: BitmapImageResource) :
        CachedGPUImageResourceHolder(), RescalableImageResource {
        private var paints = 0

        override val width: Int = 4
        override val height: Int = 4

        override fun scale(density: Float, scale: IconScale, painted: PaintedSize?): BitmapImageResource =
            bitmaps[minOf(paints++, bitmaps.lastIndex)]

        override fun calculateExpectedDimensions(density: Float, scale: IconScale): Bounds = expected
    }

    /** An opaque bitmap of [color]. It reads a pixel from its row-major array, as an AWT image does. */
    private class SolidBitmap(override val width: Int, override val height: Int, private val color: Color = RED) :
        BitmapImageResource {
        override fun getRGBPixels(): IntArray = IntArray(width * height) { color.toArgb() }

        override fun readPrefetchedPixel(pixels: IntArray, x: Int, y: Int): Int? = pixels.getOrNull(y * width + x)

        override fun getBandOffsetsToSRGB(): IntArray = intArrayOf(0, 1, 2, 3)
    }

    /** The scale 1. [ScriptedImage] ignores the scale, so it does not need the units of an icon manager. */
    private object UnitScale : IconScale {
        override fun toFactor(density: Float, originalWidth: Int, originalHeight: Int, contextScale: Float): Float = 1f
    }

    private companion object {
        val RED = Color(0xFFFF0000)
        val BLUE = Color(0xFF0000FF)
        val SCALE: IconScale = UnitScale
    }
}
