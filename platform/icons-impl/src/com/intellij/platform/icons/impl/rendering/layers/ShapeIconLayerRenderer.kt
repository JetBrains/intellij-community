// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.design.Circle
import com.intellij.platform.icons.design.Rectangle
import com.intellij.platform.icons.impl.layers.ShapeIconLayer
import com.intellij.platform.icons.impl.modifiers.asFractionalPixels
import com.intellij.platform.icons.rendering.DrawMode
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.RenderingContext
import kotlin.math.roundToInt
import org.jetbrains.annotations.ApiStatus

class ShapeIconLayerRenderer(val layer: ShapeIconLayer, val renderingContext: RenderingContext) : IconLayerRenderer {
    override val layout: LayerLayout = applyLayout()

    private fun applyLayout(): LayerLayout {
        val dimensions =
            when (layer.shape) {
                is Circle -> {
                    CompoundDimensions((layer.shape.radius * 2).compoundSize(), (layer.shape.radius * 2).compoundSize())
                }
                is Rectangle -> {
                    CompoundDimensions(layer.shape.width.compoundSize(), layer.shape.height.compoundSize())
                }
            }
        return applyLayout(layer.modifier, dimensions.width, dimensions.height)
    }

    override fun render(paintingContext: LayerPaintingContext) {
        render(paintingContext, MeasurePass())
    }

    /**
     * Draws the shape at its draw bounds. The cutout is drawn first, outside the clip of the layer. Then the shape is
     * drawn inside the clip.
     */
    @ApiStatus.Internal
    override fun render(paintingContext: LayerPaintingContext, pass: MeasurePass) {
        val placement = layout.placement(paintingContext, pass)
        val bounds = placement.bounds
        val cutoutMargin = layout.cutoutMargin?.asFractionalPixels(paintingContext.scaling) ?: 0f
        when (layer.shape) {
            is Circle -> {
                val radius = layer.shape.radius.asFractionalPixels(paintingContext.scaling) * placement.scale
                val roundRadius = radius.roundToInt()
                if (cutoutMargin != 0f) {
                    paintingContext.drawCircle(
                        layer.color,
                        bounds.x + roundRadius,
                        bounds.y + roundRadius,
                        radius + cutoutMargin.roundToInt(),
                        1f,
                        DrawMode.Clear,
                    )
                }
                paintingContext.withClip(placement.clip) {
                    paintingContext.drawCircle(layer.color, bounds.x + roundRadius, bounds.y + roundRadius, radius, 1f)
                }
            }
            is Rectangle -> {
                if (cutoutMargin > 0f) {
                    val cutoutMargin2 = cutoutMargin + cutoutMargin
                    paintingContext.drawRect(
                        layer.color,
                        bounds.x - cutoutMargin.roundToInt(),
                        bounds.y - cutoutMargin.roundToInt(),
                        bounds.width + cutoutMargin2.roundToInt(),
                        bounds.height + cutoutMargin2.roundToInt(),
                        1f,
                        DrawMode.Clear,
                    )
                }
                paintingContext.withClip(placement.clip) {
                    paintingContext.drawRect(layer.color, bounds.x, bounds.y, bounds.width, bounds.height, 1f)
                }
            }
        }
    }
}
