// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.design

import com.intellij.platform.icons.design.IconUnit
import com.intellij.platform.icons.impl.modifiers.asFractionalPixels
import com.intellij.platform.icons.impl.rendering.DefaultScalingContext
import com.intellij.platform.icons.impl.rendering.iconScale
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.scale.FactorScale
import com.intellij.platform.icons.scale.FillAreaScale
import com.intellij.platform.icons.scale.FitAreaScale
import com.intellij.platform.icons.scale.IconScale
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

@Serializable
class DefaultFactorScale(override val factor: Double) : FactorScale {
    override fun toFactor(density: Float, originalWidth: Int, originalHeight: Int, contextScale: Float): Float =
        factor.toFloat()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as DefaultFactorScale

        return factor == other.factor
    }

    override fun hashCode(): Int = factor.hashCode()
}

@Serializable
class DefaultFitAreaScale(
    override val width: IconUnit,
    override val height: IconUnit,
    override val relative: Boolean,
    override val upscale: Boolean = true,
    override val downscale: Boolean = true,
) : FitAreaScale {
    /** The constructor without [upscale] and [downscale], kept for binary compatibility. */
    constructor(
        width: IconUnit,
        height: IconUnit,
        relative: Boolean,
    ) : this(width, height, relative, upscale = true, downscale = true)

    override fun toFactor(density: Float, originalWidth: Int, originalHeight: Int, contextScale: Float): Float =
        toFactor(density, originalWidth, originalHeight, contextScale, iconScale = 1f)

    /** [toFactor] in a context with the scale of the whole icon [iconScale]: an area with `relative = false` keeps it. */
    internal fun toFactor(density: Float, originalWidth: Int, originalHeight: Int, contextScale: Float, iconScale: Float): Float {
        if (originalWidth <= 0 || originalHeight <= 0) return 0f
        val scaling = DefaultScalingContext(density, if (relative) contextScale else iconScale)
        val realWidth = width.asFractionalPixels(scaling)
        val realHeight = height.asFractionalPixels(scaling)
        val widthFactor = realWidth / originalWidth
        val heightFactor = realHeight / originalHeight
        var factor = widthFactor.coerceAtMost(heightFactor)
        if (!upscale) factor = factor.coerceAtMost(1f)
        if (!downscale) factor = factor.coerceAtLeast(1f)
        return factor
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as DefaultFitAreaScale

        if (relative != other.relative) return false
        if (upscale != other.upscale) return false
        if (downscale != other.downscale) return false
        if (width != other.width) return false
        if (height != other.height) return false

        return true
    }

    override fun hashCode(): Int {
        var result = relative.hashCode()
        result = 31 * result + upscale.hashCode()
        result = 31 * result + downscale.hashCode()
        result = 31 * result + width.hashCode()
        result = 31 * result + height.hashCode()
        return result
    }

    override fun toString(): String =
        "DefaultFitAreaScale(width=$width, height=$height, relative=$relative, upscale=$upscale, downscale=$downscale)"
}

@Serializable
class DefaultFillAreaScale(
    override val width: IconUnit,
    override val height: IconUnit,
    override val relative: Boolean,
) : FillAreaScale {
    override fun toFactor(density: Float, originalWidth: Int, originalHeight: Int, contextScale: Float): Float =
        toFactor(density, originalWidth, originalHeight, contextScale, iconScale = 1f)

    /** [toFactor] in a context with the scale of the whole icon [iconScale]: an area with `relative = false` keeps it. */
    internal fun toFactor(density: Float, originalWidth: Int, originalHeight: Int, contextScale: Float, iconScale: Float): Float {
        if (originalWidth <= 0 || originalHeight <= 0) return 0f
        val scaling = DefaultScalingContext(density, if (relative) contextScale else iconScale)
        val realWidth = width.asFractionalPixels(scaling)
        val realHeight = height.asFractionalPixels(scaling)
        val widthFactor = realWidth / originalWidth
        val heightFactor = realHeight / originalHeight
        return widthFactor.coerceAtLeast(heightFactor)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as DefaultFillAreaScale

        if (relative != other.relative) return false
        if (width != other.width) return false
        if (height != other.height) return false

        return true
    }

    override fun hashCode(): Int {
        var result = relative.hashCode()
        result = 31 * result + width.hashCode()
        result = 31 * result + height.hashCode()
        return result
    }

    override fun toString(): String = "DefaultFillAreaScale(width=$width, height=$height, relative=$relative)"
}

/**
 * The scale [area], then the scale of the whole icon by [factor]. A Swing icon gets it when a factor follows a fit or a
 * fill, for example `scaled(fillArea(..)).scaled(factor(2f))`. The area applies in a context with the scale of the whole
 * icon [factor], so a nested area with `relative = false` is scaled by [factor] too.
 */
@ApiStatus.Internal
@Serializable
class ScaledIconScale(val area: IconScale, val factor: Double) : IconScale {
    override fun toFactor(density: Float, originalWidth: Int, originalHeight: Int, contextScale: Float): Float {
        val factor = factor.toFloat()
        val width = (originalWidth * factor).roundToInt()
        val height = (originalHeight * factor).roundToInt()
        return factor * area.toFactor(density, width, height, contextScale * factor)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as ScaledIconScale

        if (factor != other.factor) return false
        if (area != other.area) return false

        return true
    }

    override fun hashCode(): Int {
        var result = area.hashCode()
        result = 31 * result + factor.hashCode()
        return result
    }

    override fun toString(): String = "ScaledIconScale(area=$area, factor=$factor)"
}

/**
 * The factor of this scale for the content [originalWidth] × [originalHeight] in [scaling]. An area with
 * `relative = false` keeps the scale of the whole icon of [scaling], see [DefaultScalingContext.iconScale]. A
 * [ScaledIconScale] does not use it: `measureScale` measures its area in a context with the scale of the whole icon.
 */
internal fun IconScale.toFactor(scaling: ScalingContext, originalWidth: Int, originalHeight: Int): Float =
    when (this) {
        is DefaultFitAreaScale ->
            toFactor(scaling.displayDensity, originalWidth, originalHeight, scaling.contextScale, scaling.iconScale)
        is DefaultFillAreaScale ->
            toFactor(scaling.displayDensity, originalWidth, originalHeight, scaling.contextScale, scaling.iconScale)
        else -> toFactor(scaling.displayDensity, originalWidth, originalHeight, scaling.contextScale)
    }
