// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.rendering

import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.filters.ColorFilter
import org.jetbrains.annotations.ApiStatus

/**
 * Abstraction of painting API, this is used to define icons or graphics that are customizable but also reusable between
 * different environments, where graphic api differ.
 */
@ApiStatus.Internal
interface LayerPaintingContext {
    val offsetX: Int
    val offsetY: Int
    val slotWidth: Int?
    val slotHeight: Int?
    val scaling: ScalingContext
    val alpha: Float?

    fun drawImage(
        image: ImageResource,
        x: Int = 0,
        y: Int = 0,
        width: Int? = null,
        height: Int? = null,
        srcX: Int = 0,
        srcY: Int = 0,
        srcWidth: Int? = null,
        srcHeight: Int? = null,
        alpha: Float = 1.0f,
        colorFilter: ColorFilter? = null,
    )

    fun drawCircle(color: Color, x: Int, y: Int, radius: Float, alpha: Float = 1f, mode: DrawMode = DrawMode.Fill)

    fun drawRect(
        color: Color,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        alpha: Float = 1f,
        mode: DrawMode = DrawMode.Fill,
    )

    fun createNestedLayer(
        x: Int? = null,
        y: Int? = null,
        slotWidth: Int? = null,
        slotHeight: Int? = null,
        scale: Float = 1f,
        alpha: Float = 1f,
        overrideColorFilter: ColorFilter? = null,
    ): LayerPaintingContext

    /**
     * A nested layer whose context is scaled by [scale]. [wholeIconScale] also scales the whole icon in it, for example
     * for a scale of the whole icon that is a layer. An ordinary layer factor gives 1. A context that does not know the
     * scale of the whole icon ignores [wholeIconScale].
     */
    fun createNestedLayer(
        x: Int?,
        y: Int?,
        slotWidth: Int?,
        slotHeight: Int?,
        scale: Float,
        wholeIconScale: Float,
        alpha: Float,
        overrideColorFilter: ColorFilter?,
    ): LayerPaintingContext = createNestedLayer(x, y, slotWidth, slotHeight, scale, alpha, overrideColorFilter)

    /**
     * Runs [block] with the drawing clipped to the rectangle at ([x], [y]) of [width] x [height]. A context that cannot
     * clip runs [block] without a clip.
     */
    fun withClip(x: Int, y: Int, width: Int, height: Int, block: () -> Unit) {
        block()
    }
}

@ApiStatus.Internal
enum class DrawMode {
    Fill,
    Clear,
    Stroke,
}

@ApiStatus.Internal
interface ScalingContext {
    val displayDensity: Float
    val contextScale: Float
}
