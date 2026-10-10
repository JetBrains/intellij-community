// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.impl.layers.findModifier
import com.intellij.platform.icons.impl.modifiers.ColorFilterModifier
import com.intellij.platform.icons.impl.modifiers.ForceDarkVariantModifier
import com.intellij.platform.icons.impl.modifiers.SizeVariantModifier
import com.intellij.platform.icons.impl.modifiers.StrokeModifier
import com.intellij.platform.icons.impl.modifiers.SvgPatcherModifier
import com.intellij.platform.icons.impl.rendering.DefaultImageModifiers
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.layers.IconLayer
import com.intellij.platform.icons.modifiers.SizeVariantPolicy
import com.intellij.platform.icons.rendering.ScalingContext
import kotlin.math.ceil

fun IconLayer.generateImageModifiers(renderingContext: DefaultRenderingContext? = null): DefaultImageModifiers {
    val theme = renderingContext?.theme?.imageModifiers() as? DefaultImageModifiers
    val caller = renderingContext?.defaultImageModifiers
    val forcedDark = findModifier<ForceDarkVariantModifier>()?.isDark ?: caller?.forcedDark
    return DefaultImageModifiers(
        colorFilter = findModifier<ColorFilterModifier>()?.colorFilter ?: caller?.colorFilter ?: theme?.colorFilter,
        svgPatcher = findModifier<SvgPatcherModifier>()?.svgPatcher ?: caller?.svgPatcher ?: theme?.svgPatcher,
        isDark = forcedDark ?: theme?.isDark ?: caller?.isDark ?: false,
        stroke = findModifier<StrokeModifier>()?.color ?: caller?.stroke ?: theme?.stroke,
        sizeVariantPolicy = findModifier<SizeVariantModifier>()?.policy ?: caller?.sizeVariantPolicy ?: theme?.sizeVariantPolicy
            ?: SizeVariantPolicy.Exact,
        forcedDark = forcedDark,
    )
}

fun ScalingContext.applyTo(px: Int): Int = applyTo(px.toDouble())

fun ScalingContext.applyTo(px: Double): Int = ceil(px * displayDensity * contextScale).toInt()

fun ScalingContext.applyTo(px: Int?): Int? {
    if (px == null) return null
    return applyTo(px)
}
