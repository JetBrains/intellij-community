// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.impl.design.ScaledIconScale
import com.intellij.platform.icons.impl.design.toFactor
import com.intellij.platform.icons.impl.modifiers.asPixels
import com.intellij.platform.icons.impl.rendering.DefaultDeferredIconRenderer
import com.intellij.platform.icons.impl.rendering.DefaultIconRenderer
import com.intellij.platform.icons.impl.rendering.DefaultScalingContext
import com.intellij.platform.icons.impl.rendering.iconScale
import com.intellij.platform.icons.impl.rendering.nested
import com.intellij.platform.icons.rendering.Bounds
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.IconRenderer
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.scale.FactorScale
import com.intellij.platform.icons.scale.FillAreaScale
import com.intellij.platform.icons.scale.FitAreaScale
import com.intellij.platform.icons.scale.IconScale
import java.util.IdentityHashMap
import kotlin.math.roundToInt
import org.jetbrains.annotations.ApiStatus

/**
 * One measure or paint of an icon: one `resolve`, one `calculateUsedDimensions` or one `render` call. It keeps the
 * measure of each layout in each context, so a layer is measured one time for one context. It also keeps the current
 * renderer of each deferred icon that it read, so one pass sees one renderer. A new pass measures again, so a layer
 * that changed its size since the last pass has its new size.
 */
@ApiStatus.Internal
class MeasurePass {
    private val measures = IdentityHashMap<LayerLayout, HashMap<ScalingContext, LayerMeasure>>()
    private val nonRelative = IdentityHashMap<LayerLayout, Boolean>()
    private val deferredRenderers = IdentityHashMap<DefaultDeferredIconRenderer, IconRenderer?>()

    internal fun measure(layout: LayerLayout, scaling: ScalingContext, compute: () -> LayerMeasure): LayerMeasure {
        measures[layout]?.get(scaling)?.let {
            return it
        }
        val measure = compute()
        measures.getOrPut(layout) { HashMap() }[scaling] = measure
        return measure
    }

    internal fun hasNonRelativeScale(layout: LayerLayout, compute: () -> Boolean): Boolean {
        nonRelative[layout]?.let {
            return it
        }
        val result = compute()
        nonRelative[layout] = result
        return result
    }

    /** The renderer of [deferred] in this pass: the one that the pass read first. */
    internal fun currentRenderer(deferred: DefaultDeferredIconRenderer): IconRenderer? =
        if (deferredRenderers.containsKey(deferred)) deferredRenderers[deferred]
        else deferred.currentRenderer.also { deferredRenderers[deferred] = it }

    /** The size of [renderer] in [scaling]. Another renderer than the default ones measures itself. */
    fun measureIcon(renderer: IconRenderer?, scaling: ScalingContext): Dimensions =
        when (renderer) {
            null -> Dimensions(0, 0)
            is DefaultIconRenderer -> renderer.measure(scaling, this)
            is DefaultDeferredIconRenderer -> renderer.measure(scaling, this)
            else -> renderer.calculateUsedDimensions(scaling)
        }

    /** Renders [renderer] in this pass. Another renderer than the default ones renders itself. */
    fun renderIcon(renderer: IconRenderer?, paintingContext: LayerPaintingContext) {
        when (renderer) {
            null -> Unit
            is DefaultIconRenderer -> renderer.render(paintingContext, this)
            is DefaultDeferredIconRenderer -> renderer.render(paintingContext, this)
            else -> renderer.render(paintingContext)
        }
    }

    /** Whether a layer of [renderer] has a scale with `relative = false`, at any depth. */
    internal fun iconHasNonRelativeScale(renderer: IconRenderer?): Boolean =
        when (renderer) {
            is DefaultIconRenderer -> renderer.hasNonRelativeScale(this)
            is DefaultDeferredIconRenderer -> iconHasNonRelativeScale(currentRenderer(renderer))
            else -> false
        }
}

/**
 * The measure of a layer in one context.
 *
 * @param consumed the layout box plus the margins.
 * @param box the layout box: the space of the layer without its margins.
 * @param draw the size of the painted content. It differs from [box] only for a fill, which centers it in [box].
 * @param factor the scale of the nested context of the layer.
 * @param wholeIconScale the scale of the whole icon that the nested context adds, see `DefaultScalingContext.iconScale`.
 * @param clips whether the layer clips its content to [box]. It is computed at the first read, because only the
 *   placement for a paint reads it, and the paint measures the content in the nested context anyway.
 */
@ApiStatus.Internal
class LayerMeasure(
    val consumed: Dimensions,
    val box: Dimensions,
    val draw: Dimensions,
    val factor: Float,
    val wholeIconScale: Float,
    clips: () -> Boolean,
) {
    val clips: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION, clips)

    override fun toString(): String =
        "LayerMeasure(consumed=$consumed, box=$box, draw=$draw, factor=$factor, wholeIconScale=$wholeIconScale, clips=$clips)"
}

/** The content of a container layer, which is measured from its layers in each context. */
@ApiStatus.Internal
interface LayerContent {
    /** The size of the content in [scaling], before the scale of the layer. */
    fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions

    /** Whether a layer in the content has a scale with `relative = false`, at any depth. */
    fun hasNonRelativeScale(pass: MeasurePass): Boolean
}

/** The measure of a scale without the margins. See [measureScale]. */
internal class ScaleMeasure(val box: Dimensions, val draw: Dimensions, val factor: Float, val wholeIconScale: Float, val clips: () -> Boolean)

/**
 * The measure of this scale for the content [content] in [scaling]. It is the one path that measures a scaled size:
 * the layouts of the layers and the whole icon use it.
 *
 * - No scale: the content keeps its size.
 * - A factor scales a leaf after the rounding. A container is measured again in the nested context.
 * - A fit of a leaf or of a container without a scale with `relative = false` ([isLinear]) scales the content after the
 *   rounding. A container clips its layers to that size only if the rounding of its layers in the nested context makes
 *   them larger. So a cutout of a nested layer usually clears the layers around the container. Another container is
 *   measured again in the nested context, so a layer with `relative = false` keeps its true size.
 * - A fill takes the area as its layout box. It draws the content as a fit does, centered in the box, and clips it.
 * - A [ScaledIconScale] applies its area in a context with the scale of the whole icon, see [ScalingContext.nested].
 *
 * [outer] and [outerFactor] are set for the area of a [ScaledIconScale]: [scaling] is then [outer] with that factor. The
 * nested context of the area is computed from [outer] in one step, as the paint computes it, so the measure and the
 * paint use the same context.
 */
internal fun IconScale?.measureScale(
    scaling: ScalingContext,
    isContainer: Boolean,
    isLinear: () -> Boolean,
    outer: ScalingContext? = null,
    outerFactor: Float = 1f,
    content: (ScalingContext) -> Dimensions,
): ScaleMeasure {
    val nested = { factor: Float -> outer?.nested(factor * outerFactor, outerFactor) ?: scaling.nested(factor) }
    when (this) {
        null -> {
            val original = content(scaling)
            return ScaleMeasure(original, original, 1f, 1f, clips = NO_CLIP)
        }
        is ScaledIconScale -> {
            val factor = factor.toFloat()
            val area = area.measureScale(scaling.nested(factor, factor), isContainer, isLinear, scaling, factor, content)
            return ScaleMeasure(area.box, area.draw, area.factor * factor, area.wholeIconScale * factor, area.clips)
        }
        is FactorScale -> {
            val factor = factor.toFloat()
            val box = if (isContainer) content(nested(factor)) else content(scaling).times(factor)
            return ScaleMeasure(box, box, factor, 1f, clips = NO_CLIP)
        }
        is FitAreaScale -> {
            val original = content(scaling)
            val factor = toFactor(scaling, original.width, original.height)
            val linear = !isContainer || isLinear()
            val box = if (linear) original.times(factor) else content(nested(factor))
            val clips = if (isContainer && linear) ({ content(nested(factor)).exceeds(box) }) else NO_CLIP
            return ScaleMeasure(box, box, factor, 1f, clips)
        }
        is FillAreaScale -> {
            val original = content(scaling)
            val factor = toFactor(scaling, original.width, original.height)
            val draw = if (!isContainer || isLinear()) original.times(factor) else content(nested(factor))
            val areaScaling = if (relative) scaling else DefaultScalingContext(scaling.displayDensity, scaling.iconScale, scaling.iconScale)
            val box = Dimensions(width.asPixels(areaScaling), height.asPixels(areaScaling))
            return ScaleMeasure(box, draw, factor, 1f, clips = CLIP)
        }
        else -> {
            val original = content(scaling)
            val factor = toFactor(scaling, original.width, original.height)
            val box = original.times(factor)
            return ScaleMeasure(box, box, factor, 1f, clips = NO_CLIP)
        }
    }
}

/** Whether this scale is an area with `relative = false`. */
internal fun IconScale?.isNonRelative(): Boolean =
    when (this) {
        is FitAreaScale -> !relative
        is FillAreaScale -> !relative
        is ScaledIconScale -> area.isNonRelative()
        else -> false
    }

private val NO_CLIP: () -> Boolean = { false }
private val CLIP: () -> Boolean = { true }

/** Whether this size is wider or higher than [box]. */
private fun Dimensions.exceeds(box: Dimensions): Boolean = width > box.width || height > box.height

private fun Dimensions.times(factor: Float): Dimensions = Dimensions((width * factor).roundToInt(), (height * factor).roundToInt())

/** A nested layer at ([x], [y]) in the nested context of [placement]. */
internal fun LayerPaintingContext.createNestedLayer(
    x: Int?,
    y: Int?,
    slotWidth: Int?,
    slotHeight: Int?,
    placement: Placement,
    alpha: Float = 1f,
): LayerPaintingContext = createNestedLayer(x, y, slotWidth, slotHeight, placement.scale, placement.wholeIconScale, alpha, null)

/** Runs [block] inside [clip], or without a clip for `null`. */
internal fun LayerPaintingContext.withClip(clip: Bounds?, block: () -> Unit) {
    if (clip == null) block() else withClip(clip.x, clip.y, clip.width, clip.height, block)
}
