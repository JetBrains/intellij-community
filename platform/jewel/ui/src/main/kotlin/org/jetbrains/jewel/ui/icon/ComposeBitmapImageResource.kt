// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.intellij.platform.icons.impl.rendering.CachedGPUImageResourceHolder
import com.intellij.platform.icons.rendering.BitmapImageResource
import com.intellij.platform.icons.rendering.Bounds
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.ImageModifiers
import com.intellij.platform.icons.rendering.RescalableImageResource
import com.intellij.platform.icons.rendering.lowlevel.GPUImageResourceHolder
import com.intellij.platform.icons.scale.IconScale
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.impl.BufferUtil

/**
 * A bitmap image file without a `@2x` file, for example an image file of the user.
 *
 * @param imageBitmap the bitmap of the image
 * @param modifiers the image modifiers of the load, or `null` for none
 */
@Suppress("RedundantVisibilityModifier")
internal class ComposeBitmapImageResource(
    public val imageBitmap: ImageBitmap,
    override val modifiers: ImageModifiers? = null,
) : BitmapImageResource, ComposeImageResource, CachedGPUImageResourceHolder() {
    override fun getRGBPixels(): IntArray {
        val skia = imageBitmap.asSkiaBitmap()
        val pixelsNativePointer = skia.peekPixels()?.addr ?: error("Failed to get pixels from skiko.")
        val pixelsBuffer = BufferUtil.getByteBufferFromPointer(pixelsNativePointer, skia.rowBytes * skia.height)
        return pixelsBuffer.asIntBuffer().array()
    }

    override fun readPrefetchedPixel(pixels: IntArray, x: Int, y: Int): Int? =
        pixels.getOrNull(y * imageBitmap.width + x)

    override fun getBandOffsetsToSRGB(): IntArray {
        val skia = imageBitmap.asSkiaBitmap()
        return when (skia.colorInfo.colorType) {
            ColorType.RGB_888X -> intArrayOf(0, 1, 2, 3)
            ColorType.BGRA_8888 -> intArrayOf(2, 1, 0, 3)
            else -> throw UnsupportedOperationException("unsupported color type ${skia.colorInfo.colorType}")
        }
    }

    override val width: Int = imageBitmap.width
    override val height: Int = imageBitmap.height
}

/**
 * A bitmap image file with an optional `@2x` file for a retina display. The size of the image is the size of [bitmap]
 * divided by [bitmapScale].
 *
 * @param bitmap the bitmap of a normal display
 * @param bitmapScale 2 if [bitmap] is a `@2x` file, else 1
 * @param retinaBitmap the `@2x` bitmap, or `null` if the image has none or [bitmap] is one
 * @param modifiers the image modifiers of the load, or `null` for none
 */
internal class ComposeScaledBitmapImageResource(
    val bitmap: ImageBitmap,
    val bitmapScale: Int,
    val retinaBitmap: ImageBitmap?,
    override val modifiers: ImageModifiers?,
) : ComposeImageResource {
    override val width: Int = bitmap.width / bitmapScale
    override val height: Int = bitmap.height / bitmapScale

    /**
     * The bitmap for a paint of [width] x [height] device pixels and its scale. The `@2x` bitmap is taken when the
     * paint is larger than the image, for example at the density 2.
     */
    fun bitmapFor(width: Int, height: Int): Pair<ImageBitmap, Int> =
        if (retinaBitmap != null && (width > this.width || height > this.height)) retinaBitmap to 2
        else bitmap to bitmapScale
}

internal fun BitmapImageResource.composeBitmap(): ImageBitmap {
    if (this is ComposeBitmapImageResource) return imageBitmap
    val cache = (this as? GPUImageResourceHolder)
    return cache?.getOrGenerateBitmap(ImageBitmap::class) { composeBitmapWithoutCaching().second }
        ?: composeBitmapWithoutCaching().second
}

internal fun RescalableImageResource.composeBitmap(density: Float, scale: IconScale): ImageBitmapView {
    val cache = (this as? GPUImageResourceHolder)
    val cached = cache?.getOrGenerateBitmap(SingleBitmapCache::class) { SingleBitmapCache() }
    if (cached != null) {
        return cached.getOrPut(this, density, scale)
    } else {
        return scale(density, scale).composeBitmap().toView()
    }
}

internal fun ImageBitmap.toView(): ImageBitmapView = ImageBitmapView(this, Dimensions(this.width, this.height))

internal class ImageBitmapView(val imageBitmap: ImageBitmap, val size: Dimensions)

private class SingleBitmapCache {
    private var lastBitmap: CachedBitmap? = null

    private class CachedBitmap(val dimensions: Bounds, var composeBitmap: ImageBitmapView, val bitmap: Bitmap)

    fun getOrPut(image: RescalableImageResource, density: Float, scale: IconScale): ImageBitmapView {
        val last = lastBitmap
        val expectedDimensions = image.calculateExpectedDimensions(density, scale)
        if (last == null) {
            return createNewBitmap(image, density, scale, expectedDimensions)
        } else {
            if (last.composeBitmap.size == expectedDimensions) {
                return last.composeBitmap
            } else if (last.dimensions.canFit(expectedDimensions)) {
                last.bitmap.setPixelsFrom(image.scale(density, scale))
                last.composeBitmap = last.composeBitmap.adjustTo(expectedDimensions)
                return last.composeBitmap
            } else {
                return createNewBitmap(image, density, scale, expectedDimensions)
            }
        }
    }

    private fun createNewBitmap(
        image: RescalableImageResource,
        density: Float,
        imageScale: IconScale,
        dimensions: Bounds,
    ): ImageBitmapView {
        val (skia, compose) = image.scale(density, imageScale).composeBitmapWithoutCaching()
        val new = CachedBitmap(dimensions, compose.toView(), skia)
        lastBitmap = new
        return new.composeBitmap
    }
}

private fun ImageBitmapView.adjustTo(dimensions: Dimensions): ImageBitmapView = ImageBitmapView(imageBitmap, dimensions)

private fun BitmapImageResource.composeBitmapWithoutCaching(): Pair<Bitmap, ImageBitmap> {
    val bitmap = Bitmap()
    bitmap.allocPixels(ImageInfo.makeS32(width, height, ColorAlphaType.UNPREMUL))
    bitmap.setPixelsFrom(this)
    return bitmap to bitmap.asComposeImageBitmap()
}

private fun Bitmap.setPixelsFrom(image: BitmapImageResource) {
    val bytesPerPixel = 4
    val pixels = ByteArray(width * height * bytesPerPixel)
    val prefetchedPixels = image.getRGBPixels()

    var k = 0
    for (y in 0 until height) {
        for (x in 0 until width) {
            val argb = image.readPrefetchedPixel(prefetchedPixels, x, y) ?: 0
            val a = (argb shr 24) and 0xff
            val r = (argb shr 16) and 0xff
            val g = (argb shr 8) and 0xff
            val b = (argb shr 0) and 0xff
            pixels[k++] = b.toByte()
            pixels[k++] = g.toByte()
            pixels[k++] = r.toByte()
            pixels[k++] = a.toByte()
        }
    }

    installPixels(pixels)
}
