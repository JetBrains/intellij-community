// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asComposeColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope.Companion.DefaultBlendMode
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import com.intellij.platform.icons.design.BlendMode as IconsBlendMode
import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.design.px
import com.intellij.platform.icons.filters.ColorFilter
import com.intellij.platform.icons.impl.filters.TintBlend
import com.intellij.platform.icons.impl.filters.TintColorFilter
import com.intellij.platform.icons.impl.rendering.DefaultScalingContext
import com.intellij.platform.icons.impl.rendering.SizeVariants
import com.intellij.platform.icons.impl.rendering.nested
import com.intellij.platform.icons.impl.rendering.zoom
import com.intellij.platform.icons.rendering.BitmapImageResource
import com.intellij.platform.icons.rendering.DrawMode
import com.intellij.platform.icons.rendering.ImageResource
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.RescalableImageResource
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.scale.fitArea
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.skia.BlendMode as SkiaBlendMode
import org.jetbrains.skia.ColorFilter as SkiaColorFilter
import org.jetbrains.skia.ColorMatrix as SkiaColorMatrix

/** A [LayerPaintingContext] implementation that delegates drawing operations to a Compose [DrawScope]. */
@InternalJewelApi
@ApiStatus.Internal
public class ComposeLayerPaintingContext(
    /** The Compose [DrawScope] to which drawing operations are delegated. */
    public val drawScope: DrawScope,
    /**
     * The horizontal offset in pixels of this layer. Used only as the fallback x position when creating a nested layer
     * via [createNestedLayer]; it is not added to the coordinates of drawing operations in this context.
     */
    public override val offsetX: Int = 0,
    /**
     * The layer's vertical offset in pixels. Used only as the fallback y position for a nested layer created via
     * [createNestedLayer]; it is not added to the coordinates of this context's own drawing operations.
     */
    public override val offsetY: Int = 0,
    /** The width of the slot in pixels, or null if unconstrained. */
    override val slotWidth: Int? = null,
    /** The height of the slot in pixels, or null if unconstrained. */
    override val slotHeight: Int? = null,
    private val overrideColorFilter: ColorFilter? = null,
    override val alpha: Float = 1f,
    /** The scaling context used to resolve display density and context scale. */
    override val scaling: ScalingContext = DefaultScalingContext(drawScope.drawContext.density.density, 1f),
) : LayerPaintingContext {
    override fun createNestedLayer(
        x: Int?,
        y: Int?,
        slotWidth: Int?,
        slotHeight: Int?,
        scale: Float,
        alpha: Float,
        overrideColorFilter: ColorFilter?,
    ): LayerPaintingContext = createNestedLayer(x, y, slotWidth, slotHeight, scale, 1f, alpha, overrideColorFilter)

    override fun createNestedLayer(
        x: Int?,
        y: Int?,
        slotWidth: Int?,
        slotHeight: Int?,
        scale: Float,
        wholeIconScale: Float,
        alpha: Float,
        overrideColorFilter: ColorFilter?,
    ): LayerPaintingContext {
        return ComposeLayerPaintingContext(
            drawScope,
            x ?: offsetX,
            y ?: offsetY,
            slotWidth,
            slotHeight,
            overrideColorFilter ?: this.overrideColorFilter,
            alpha * this.alpha,
            scaling.nested(scale, wholeIconScale),
        )
    }

    /** Clips the drawing of [block] to the rectangle. */
    override fun withClip(x: Int, y: Int, width: Int, height: Int, block: () -> Unit) {
        drawScope.clipRect(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat()) { block() }
    }

    override fun drawCircle(color: Color, x: Int, y: Int, radius: Float, alpha: Float, mode: DrawMode) {
        val style =
            if (mode == DrawMode.Stroke) {
                Fill
            } else Fill // TODO Support strokes
        val blendMode =
            if (mode == DrawMode.Clear) {
                BlendMode.Clear
            } else DefaultBlendMode
        drawScope.drawCircle(
            color.toCompose(),
            radius,
            Offset(x.toFloat(), y.toFloat()),
            alpha * this.alpha,
            style = style,
            blendMode = blendMode,
        )
    }

    override fun drawRect(color: Color, x: Int, y: Int, width: Int, height: Int, alpha: Float, mode: DrawMode) {
        val style =
            if (mode == DrawMode.Stroke) {
                Fill
            } else Fill // TODO Support strokes
        val blendMode =
            if (mode == DrawMode.Clear) {
                BlendMode.Clear
            } else DefaultBlendMode
        drawScope.drawRect(
            color.toCompose(),
            Offset(x.toFloat(), y.toFloat()),
            Size(width.toFloat(), height.toFloat()),
            alpha * this.alpha,
            style = style,
            blendMode = blendMode,
        )
    }

    override fun drawImage(
        image: ImageResource,
        x: Int,
        y: Int,
        width: Int?,
        height: Int?,
        srcX: Int,
        srcY: Int,
        srcWidth: Int?,
        srcHeight: Int?,
        alpha: Float,
        colorFilter: ColorFilter?,
    ) {
        // The override of the layer comes first, then the filter of the call, then the filter of the load.
        val filter = overrideColorFilter ?: colorFilter ?: (image as? ComposeImageResource)?.modifiers?.colorFilter
        when (image) {
            is BitmapImageResource -> {
                drawImage(image, x, y, width, height, srcX, srcY, srcWidth, srcHeight, alpha, filter)
            }
            is RescalableImageResource -> {
                drawImage(image, x, y, width, height, srcX, srcY, srcWidth, srcHeight, alpha, filter)
            }
            is ComposePainterImageResource -> {
                drawComposeImage(image, x, y, width, height, srcX, srcY, srcWidth, srcHeight, alpha, filter)
            }
            is ComposeScaledBitmapImageResource -> {
                val targetWidth = width ?: image.width
                val targetHeight = height ?: image.height
                val (bitmap, scale) = image.bitmapFor(targetWidth, targetHeight)
                // the source rectangle is in the pixels of the bitmap
                drawComposeImage(
                    bitmap.toView(),
                    x,
                    y,
                    targetWidth,
                    targetHeight,
                    srcX * scale,
                    srcY * scale,
                    srcWidth?.times(scale),
                    srcHeight?.times(scale),
                    alpha,
                    filter,
                )
            }
        }
    }

    private fun drawImage(
        image: BitmapImageResource,
        x: Int,
        y: Int,
        width: Int?,
        height: Int?,
        srcX: Int,
        srcY: Int,
        srcWidth: Int?,
        srcHeight: Int?,
        alpha: Float,
        colorFilter: ColorFilter?,
    ) {
        drawComposeImage(
            image.composeBitmap().toView(),
            x,
            y,
            width,
            height,
            srcX,
            srcY,
            srcWidth,
            srcHeight,
            alpha,
            colorFilter,
        )
    }

    private fun drawImage(
        image: RescalableImageResource,
        x: Int,
        y: Int,
        width: Int?,
        height: Int?,
        srcX: Int,
        srcY: Int,
        srcWidth: Int?,
        srcHeight: Int?,
        alpha: Float,
        colorFilter: ColorFilter?,
    ) {
        val realWidth = width ?: image.width
        val realHeight = height ?: image.height
        if (realWidth == null || realHeight == null) return
        // the exact logical size selects a size variant, as in Swing: the device pixels alone can miss it
        val imageWidth = image.width
        val imageHeight = image.height
        val painted =
            if (imageWidth != null && imageHeight != null) {
                SizeVariants.paintedSize(imageWidth, imageHeight, realWidth, realHeight, scaling)
            } else {
                null
            }
        val scaledImage =
            image.composeBitmap(scaling.displayDensity, fitArea(realWidth.px, realHeight.px), painted, scaling.zoom)
        drawComposeImage(scaledImage, x, y, width, height, srcX, srcY, srcWidth, srcHeight, alpha, colorFilter)
    }

    @Suppress("UnusedParameter")
    private fun drawComposeImage(
        image: ComposePainterImageResource,
        x: Int,
        y: Int,
        width: Int?,
        height: Int?,
        srcX: Int,
        srcY: Int,
        srcWidth: Int?,
        srcHeight: Int?,
        alpha: Float,
        colorFilter: ColorFilter?,
    ) {
        if (image.width == 0 || image.height == 0) return
        if (width == 0 || height == 0) return
        if (srcWidth == 0 || srcHeight == 0) return
        val targetSize = IntSize(width ?: image.width, height ?: image.height)
        val painter = image.painterFor(targetSize.width, targetSize.height, scaling)
        val size = Size(targetSize.width.toFloat(), targetSize.height.toFloat())
        drawScope.translate(x.toFloat(), y.toFloat()) {
            drawTinted(Rect(Offset.Zero, size), alpha * this@ComposeLayerPaintingContext.alpha, colorFilter) {
                drawAlpha,
                drawColorFilter ->
                with(painter) { draw(size, drawAlpha, drawColorFilter) }
            }
        }
    }

    private fun drawComposeImage(
        image: ImageBitmapView,
        x: Int,
        y: Int,
        width: Int?,
        height: Int?,
        srcX: Int,
        srcY: Int,
        srcWidth: Int?,
        srcHeight: Int?,
        alpha: Float,
        colorFilter: ColorFilter? = null,
    ) {
        if (image.imageBitmap.width == 0 || image.imageBitmap.height == 0) return
        if (image.size.width == 0 || image.size.height == 0) return
        val targetSize = IntSize(width ?: image.size.width, height ?: image.size.height)
        if (targetSize.width == 0 || targetSize.height == 0) return
        val bounds = Rect(Offset(x.toFloat(), y.toFloat()), targetSize.toSize())
        drawTinted(bounds, alpha * this.alpha, colorFilter) { drawAlpha, drawColorFilter ->
            drawImage(
                image.imageBitmap,
                IntOffset(srcX, srcY),
                IntSize(srcWidth ?: image.size.width, srcHeight ?: image.size.height),
                dstOffset = IntOffset(x, y),
                dstSize = targetSize,
                alpha = drawAlpha,
                colorFilter = drawColorFilter,
                filterQuality = FilterQuality.Low,
            )
        }
    }

    /**
     * Calls [draw] to paint an image in [bounds] with [colorFilter]. The result agrees with [TintBlend], the shared
     * definition of the tint.
     *
     * An [IconsBlendMode.SrcIn] tint gives the alpha of the image times the alpha of the tint, so [draw] paints with
     * the Compose filter. A Compose tint in another mode composites with source-over, so it also paints the transparent
     * pixels. For such a tint, [draw] paints the image two times in nested layers. The first draw blends the tint with
     * the pixel color made opaque. The second draw masks the result by the alpha of the image with [BlendMode.DstIn].
     * Both layers are restored also when [draw] throws.
     */
    private fun drawTinted(
        bounds: Rect,
        alpha: Float,
        colorFilter: ColorFilter?,
        draw: DrawScope.(alpha: Float, colorFilter: androidx.compose.ui.graphics.ColorFilter?) -> Unit,
    ) {
        val tint = colorFilter as? TintColorFilter
        if (tint == null || !tint.blendMode.needsAlphaMask()) {
            drawScope.draw(alpha, colorFilter?.toCompose())
            return
        }
        val canvas = drawScope.drawContext.canvas
        canvas.withSaveLayer(bounds, Paint()) {
            drawScope.draw(1f, tint.toOpaqueBlend())
            val mask =
                Paint().apply {
                    blendMode = BlendMode.DstIn
                    this.alpha = alpha
                }
            canvas.withSaveLayer(bounds, mask) { drawScope.draw(1f, null) }
        }
    }
}

/** Makes each pixel opaque and keeps its straight color. The matrix of Skia works on straight colors. */
private val opaqueColorFilter =
    SkiaColorFilter.makeMatrix(
        SkiaColorMatrix(
            1f,
            0f,
            0f,
            0f,
            0f, //
            0f,
            1f,
            0f,
            0f,
            0f, //
            0f,
            0f,
            1f,
            0f,
            0f, //
            0f,
            0f,
            0f,
            0f,
            1f,
        )
    )

/**
 * The blend of the tint with the pixel color made opaque. The result is the color of [TintBlend], but it is opaque
 * everywhere, also on a transparent pixel. A [BlendMode.DstIn] mask must restore the alpha of the image.
 */
private fun TintColorFilter.toOpaqueBlend(): androidx.compose.ui.graphics.ColorFilter =
    SkiaColorFilter.makeComposed(
            SkiaColorFilter.makeBlend(color.toCompose().toArgb(), blendMode.toSkia()),
            opaqueColorFilter,
        )
        .asComposeColorFilter()

/** [IconsBlendMode.SrcIn] leaves transparent pixels transparent, so it needs no mask. */
private fun IconsBlendMode.needsAlphaMask(): Boolean =
    when (this) {
        IconsBlendMode.SrcIn -> false
        IconsBlendMode.Hue,
        IconsBlendMode.Saturation,
        IconsBlendMode.Luminosity,
        IconsBlendMode.Color,
        IconsBlendMode.Multiply -> true
    }

private fun IconsBlendMode.toSkia(): SkiaBlendMode =
    when (this) {
        IconsBlendMode.SrcIn -> SkiaBlendMode.SRC_IN
        IconsBlendMode.Hue -> SkiaBlendMode.HUE
        IconsBlendMode.Saturation -> SkiaBlendMode.SATURATION
        IconsBlendMode.Luminosity -> SkiaBlendMode.LUMINOSITY
        IconsBlendMode.Color -> SkiaBlendMode.COLOR
        IconsBlendMode.Multiply -> SkiaBlendMode.MULTIPLY
    }
