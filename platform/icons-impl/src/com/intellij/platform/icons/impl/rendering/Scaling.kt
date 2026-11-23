// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering

import com.intellij.platform.icons.impl.design.ScaledIconScale
import com.intellij.platform.icons.impl.rendering.layers.MeasurePass
import com.intellij.platform.icons.impl.rendering.layers.measureScale
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.IconRenderer
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.scale.FactorScale
import com.intellij.platform.icons.scale.IconScale
import org.jetbrains.annotations.ApiStatus

fun IconRenderer.resolve(density: Float, scale: IconScale?): ResolvedScalingContext = resolve(density, scale, 1f)

/**
 * The size of the icon and the scaling context to render it at [density], with its [scale]. [contextScale] scales every
 * unit of the icon, for example the IDE zoom of a Swing renderer. It is the zoom of the context, see
 * [DefaultScalingContext.zoom].
 *
 * A [FactorScale] and a [ScaledIconScale] scale the whole icon: the icon measures and paints in a context with that
 * factor, see [DefaultScalingContext.iconScale]. So a nested fit with `relative = false` has the same size in both. A fit
 * or a fill of the whole icon is measured as the scale of a layer. A fit of an icon without a layer with
 * `relative = false` never exceeds its area. Another fit measures the icon again in the scaled context, so a layer with
 * `relative = false` keeps its true size, and the size can differ from the area by the rounding. A fill takes the size of
 * its area, and its content is centered in it, see [ResolvedScalingContext.drawOffsetX].
 */
fun IconRenderer.resolve(density: Float, scale: IconScale?, contextScale: Float): ResolvedScalingContext {
    val pass = MeasurePass()
    if (scale is FactorScale) {
        val factor = scale.factor.toFloat()
        val context = DefaultScalingContext(density, contextScale * factor, iconScale = factor, zoom = contextScale)
        return ResolvedScalingContext(pass.measureIcon(this, context), context)
    }
    val base = DefaultScalingContext(density, contextScale, iconScale = 1f, zoom = contextScale)
    val measure =
        scale.measureScale(base, isContainer = true, isLinear = { !pass.iconHasNonRelativeScale(this) }) {
            pass.measureIcon(this, it)
        }
    return ResolvedScalingContext(
        measure.box,
        base.nested(measure.factor, measure.wholeIconScale),
        drawOffsetX = (measure.box.width - measure.draw.width) / 2,
        drawOffsetY = (measure.box.height - measure.draw.height) / 2,
    )
}

/**
 * The size of an icon and the context to render it in, see [resolve]. The icon draws its content at ([drawOffsetX],
 * [drawOffsetY]) and clips it to [finalDimensions]. The offsets are not 0 only for a fill of the whole icon.
 */
class ResolvedScalingContext(val finalDimensions: Dimensions, val context: ScalingContext) {
    /** The horizontal offset of the content. A fill centers its content, so the offset can be negative. */
    @get:ApiStatus.Internal
    var drawOffsetX: Int = 0
        private set

    /** The vertical offset of the content. A fill centers its content, so the offset can be negative. */
    @get:ApiStatus.Internal
    var drawOffsetY: Int = 0
        private set

    @ApiStatus.Internal
    constructor(
        finalDimensions: Dimensions,
        context: ScalingContext,
        drawOffsetX: Int,
        drawOffsetY: Int,
    ) : this(finalDimensions, context) {
        this.drawOffsetX = drawOffsetX
        this.drawOffsetY = drawOffsetY
    }
}
