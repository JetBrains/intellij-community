// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.design.DisplayPoint
import com.intellij.platform.icons.design.IconAlign
import com.intellij.platform.icons.design.IconHorizontalAlign
import com.intellij.platform.icons.design.IconUnit
import com.intellij.platform.icons.design.IconVerticalAlign
import com.intellij.platform.icons.design.Pixel
import com.intellij.platform.icons.design.dp
import com.intellij.platform.icons.design.px
import com.intellij.platform.icons.filters.ColorFilter
import com.intellij.platform.icons.impl.design.DefaultDisplayPoint
import com.intellij.platform.icons.impl.design.DefaultPixel
import com.intellij.platform.icons.impl.modifiers.asPixels
import com.intellij.platform.icons.rendering.Bounds
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.scale.FactorScale
import com.intellij.platform.icons.scale.FillAreaScale
import com.intellij.platform.icons.scale.FitAreaScale
import com.intellij.platform.icons.scale.IconScale
import kotlin.math.roundToInt
import org.jetbrains.annotations.ApiStatus

open class LayerLayout(
    val leftMargin: CompoundSize,
    val topMargin: CompoundSize,
    val rightMargin: CompoundSize,
    val bottomMargin: CompoundSize,
    val width: CompoundSize,
    val height: CompoundSize,
    val colorFilter: ColorFilter? = null,
    val alpha: Float = 1f,
    val cutoutMargin: IconUnit? = null,
    val stroke: Color? = null,
    val align: IconAlign? = null,
    val scale: IconScale? = null,
) {
    /**
     * The content of a container layer, measured in each context. Without it, the content has the size of [width] and
     * [height].
     */
    @Volatile
    internal var content: LayerContent? = null
        private set

    internal fun withContent(content: LayerContent?): LayerLayout = also { it.content = content }

    /** A copy keeps [content] while it has the same [width] and [height]. Else it has the size of [width] and [height]. */
    fun copy(
        leftMargin: CompoundSize = this.leftMargin,
        topMargin: CompoundSize = this.topMargin,
        rightMargin: CompoundSize = this.rightMargin,
        bottomMargin: CompoundSize = this.bottomMargin,
        width: CompoundSize = this.width,
        height: CompoundSize = this.height,
        colorFilter: ColorFilter? = this.colorFilter,
        alpha: Float = this.alpha,
        cutoutMargin: IconUnit? = this.cutoutMargin,
        stroke: Color? = this.stroke,
        align: IconAlign? = this.align,
        scale: IconScale? = this.scale,
    ): LayerLayout =
        LayerLayout(
                leftMargin,
                topMargin,
                rightMargin,
                bottomMargin,
                width,
                height,
                colorFilter,
                alpha,
                cutoutMargin,
                stroke,
                align,
                scale,
            )
            .withContent(if (width === this.width && height === this.height) content else null)

    /**
     * The space of the layer before the density and the scale are known. It is exact only for a leaf layout: a container
     * has no size without a context, see [measure]. A factor and an area without a limit apply. A limited fit keeps the
     * size of the content.
     */
    @Deprecated(
        "A container has no size without a context, so this gives only its margins. Use consumedSpace(ScalingContext).",
        ReplaceWith("consumedSpace(scaling)"),
    )
    fun consumedSpace(): CompoundDimensions {
        val dimensions = scale.applyTo(CompoundDimensions(width, height))
        return CompoundDimensions(
            leftMargin + dimensions.width + rightMargin,
            topMargin + dimensions.height + bottomMargin,
        )
    }

    /** The space of the layer in [scaling], with its margins. See [measure]. */
    fun consumedSpace(scaling: ScalingContext): Dimensions = measure(scaling, MeasurePass()).consumed

    /**
     * The measure of the layer in [scaling], in [pass]. The scale of the layer applies to its content as `measureScale`
     * describes it. [pass] keeps the measure, so each layer is measured one time for one context.
     */
    @ApiStatus.Internal
    fun measure(scaling: ScalingContext, pass: MeasurePass): LayerMeasure =
        pass.measure(this, scaling) {
            val content = content
            val measure =
                scale.measureScale(
                    scaling,
                    isContainer = content != null,
                    isLinear = { content?.hasNonRelativeScale(pass) != true },
                ) { nested ->
                    content?.measure(nested, pass)
                        ?: Dimensions(width.asPixels(nested).coerceAtLeast(0), height.asPixels(nested).coerceAtLeast(0))
                }
            val horizontal = leftMargin.asPixels(scaling) + rightMargin.asPixels(scaling)
            val vertical = topMargin.asPixels(scaling) + bottomMargin.asPixels(scaling)
            LayerMeasure(
                Dimensions(measure.box.width + horizontal, measure.box.height + vertical),
                measure.box,
                measure.draw,
                measure.factor,
                measure.wholeIconScale,
                measure.clips,
            )
        }

    /** Whether the scale of this layer or a scale in its content has `relative = false`, at any depth. */
    @ApiStatus.Internal
    fun hasNonRelativeScale(pass: MeasurePass): Boolean =
        pass.hasNonRelativeScale(this) { scale.isNonRelative() || content?.hasNonRelativeScale(pass) == true }

    /** The bounds of the layer in [context]. See [placement] with a pass. */
    fun placement(context: LayerPaintingContext): Placement = placement(context, MeasurePass())

    /**
     * The bounds of the layer in [context], from its measure in [pass]. [Placement.bounds] are the draw bounds. A fill
     * centers them in the layout box, so an offset can be negative. [Placement.clip] is the layout box when the layer
     * clips its content.
     */
    @ApiStatus.Internal
    fun placement(context: LayerPaintingContext, pass: MeasurePass): Placement {
        val measure = measure(context.scaling, pass)
        val box = Bounds(leftMargin.asPixels(context.scaling), topMargin.asPixels(context.scaling), measure.box.width, measure.box.height)
        var verticalOffset = 0
        var horizontalOffset = 0
        if (align != null) {
            val bottom = bottomMargin.asPixels(context.scaling)
            val right = rightMargin.asPixels(context.scaling)
            val slotHeight = context.slotHeight
            val slotWidth = context.slotWidth
            if (slotHeight != null && slotHeight > 0) {
                if (align.verticalAlign == IconVerticalAlign.Center) {
                    verticalOffset = slotHeight / 2 - box.height / 2 - box.y
                } else if (align.verticalAlign == IconVerticalAlign.Bottom) {
                    verticalOffset = slotHeight - box.y - bottom - box.height
                }
            }
            if (slotWidth != null && slotWidth > 0) {
                if (align.horizontalAlign == IconHorizontalAlign.Center) {
                    horizontalOffset = slotWidth / 2 - box.width / 2 - box.x
                } else if (align.horizontalAlign == IconHorizontalAlign.Right) {
                    horizontalOffset = slotWidth - box.x - right - box.width
                }
            }
        }
        val boxX = box.x + context.offsetX + horizontalOffset
        val boxY = box.y + context.offsetY + verticalOffset
        val bounds =
            Bounds(
                boxX + (measure.box.width - measure.draw.width) / 2,
                boxY + (measure.box.height - measure.draw.height) / 2,
                measure.draw.width,
                measure.draw.height,
            )
        val clip = if (measure.clips) Bounds(boxX, boxY, measure.box.width, measure.box.height) else null
        return Placement(bounds, measure.factor, clip, measure.wholeIconScale)
    }
}

/** A layout of a layer whose [content] is measured in each context. */
internal fun contentLayout(content: LayerContent): LayerLayout {
    val zero = 0.dp.compoundSize()
    return LayerLayout(zero, zero, zero, zero, zero, zero).withContent(content)
}

/**
 * The place of a layer. [bounds] are the draw bounds, and [scale] is the scale of the nested context of the layer.
 */
class Placement(val bounds: Bounds, val scale: Float = 1f) {
    /** The layout box, if the layer clips its content to it. */
    @get:ApiStatus.Internal
    var clip: Bounds? = null
        private set

    /** The scale of the whole icon that the nested context adds, see `DefaultScalingContext.iconScale`. */
    @get:ApiStatus.Internal
    var wholeIconScale: Float = 1f
        private set

    @ApiStatus.Internal
    constructor(bounds: Bounds, scale: Float, clip: Bounds?, wholeIconScale: Float) : this(bounds, scale) {
        this.clip = clip
        this.wholeIconScale = wholeIconScale
    }
}

/** This scale applied to [dimensions] before the context is known, see [LayerLayout.consumedSpace]. */
private fun IconScale?.applyTo(dimensions: CompoundDimensions): CompoundDimensions {
    return when (this) {
        is FitAreaScale if !upscale || !downscale -> dimensions
        is FitAreaScale -> CompoundDimensions(width.compoundSize(), height.compoundSize())
        is FillAreaScale -> CompoundDimensions(width.compoundSize(), height.compoundSize())
        is FactorScale -> CompoundDimensions(dimensions.width * factor.toFloat(), dimensions.height * factor.toFloat())
        else -> dimensions
    }
}

class CompoundDimensions(val width: CompoundSize, val height: CompoundSize) {
    fun asPixels(scaling: ScalingContext): Dimensions =
        Dimensions(width.asPixels(scaling).coerceAtLeast(0), height.asPixels(scaling).coerceAtLeast(0))
}

/**
 * CompoundSize is used to calculate generic layout, without knowing density.
 *
 * @param pixels - pixels size
 * @param dp - density-independent pixels size
 * @param nestedCompounds - list of nested CompoundSize instances, when density is known, the sum will be added to the
 *   result
 * @param pickMaxSet - list of CompoundSize instances, when density is known, the biggest will be picked and added to
 *   the result
 */
class CompoundSize(
    val pixels: Pixel,
    val dp: DisplayPoint,
    val nestedCompounds: List<CompoundSize> = emptyList(),
    val pickMaxSet: List<CompoundSize> = emptyList(),
    val multiplier: Float = 1f,
) {
    operator fun plus(other: CompoundSize): CompoundSize =
        if (other.pickMaxSet.isNotEmpty() || multiplier != 1f || other.multiplier != 1f) {
            CompoundSize(0.px, 0.dp, listOf(this, other))
        } else {
            CompoundSize(pixels + other.pixels, dp + other.dp, nestedCompounds + other.nestedCompounds)
        }

    operator fun times(other: Float): CompoundSize = CompoundSize(pixels, dp, nestedCompounds, pickMaxSet, multiplier * other)

    operator fun times(other: Double): CompoundSize = times(other.toFloat())

    fun asPixels(scaling: ScalingContext, scale: Float = 1f): Int {
        val nested = nestedCompounds.sumOf { it.asPixels(scaling, scale) }
        val maxed = pickMaxSet.maxOfOrNull { it.asPixels(scaling, scale) } ?: 0
        return ((pixels.asPixels(scaling, scale) + dp.asPixels(scaling, scale) + nested + maxed) * multiplier)
            .roundToInt()
    }
}

fun IconUnit.compoundSize(): CompoundSize =
    when (this) {
        is DisplayPoint -> CompoundSize(DefaultPixel(0), this)
        is Pixel -> CompoundSize(this, DefaultDisplayPoint(0.0))
    }

@Deprecated(LIST_SIZE_DEPRECATION)
fun List<CompoundSize>.maxCompoundSize(): CompoundSize =
    CompoundSize(DefaultPixel(0), DefaultDisplayPoint(0.0), emptyList(), this)

@Deprecated(LIST_SIZE_DEPRECATION)
fun <TItem> List<TItem>.maxCompoundSize(compound: (TItem) -> CompoundDimensions): CompoundDimensions {
    val widths = mutableListOf<CompoundSize>()
    val heights = mutableListOf<CompoundSize>()
    for (item in this) {
        val dimensions = compound(item)
        widths.add(dimensions.width)
        heights.add(dimensions.height)
    }
    return CompoundDimensions(widths.maxCompoundSize(), heights.maxCompoundSize())
}

@Deprecated(LIST_SIZE_DEPRECATION)
fun <TItem> List<TItem>.compoundWidthSumHeightMax(compound: (TItem) -> CompoundDimensions): CompoundDimensions {
    var width = CompoundSize(DefaultPixel(0), DefaultDisplayPoint(0.0))
    val heights = mutableListOf<CompoundSize>()
    for (item in this) {
        val dimensions = compound(item)
        width += dimensions.width
        heights.add(dimensions.height)
    }
    return CompoundDimensions(width, heights.maxCompoundSize())
}

@Deprecated(LIST_SIZE_DEPRECATION)
fun <TItem> List<TItem>.compoundHeightSumWidthMax(compound: (TItem) -> CompoundDimensions): CompoundDimensions {
    val widths = mutableListOf<CompoundSize>()
    var height = CompoundSize(DefaultPixel(0), DefaultDisplayPoint(0.0))
    for (item in this) {
        val dimensions = compound(item)
        widths.add(dimensions.width)
        height += dimensions.height
    }
    return CompoundDimensions(widths.maxCompoundSize(), height)
}

private const val LIST_SIZE_DEPRECATION =
    "The containers measure their layers in a context, see LayerLayout.consumedSpace(ScalingContext)."
