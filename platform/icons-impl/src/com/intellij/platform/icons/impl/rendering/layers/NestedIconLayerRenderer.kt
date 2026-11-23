// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.impl.layers.NestedIconLayer
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.rendering.createRenderer
import org.jetbrains.annotations.ApiStatus

class NestedIconLayerRenderer(private val layer: NestedIconLayer, renderingContext: DefaultRenderingContext) :
    IconLayerRenderer {
    private val renderer = layer.iconDescriptor.createRenderer(renderingContext.adjustTo(layer))

    /**
     * The content of the layer: the nested icon, measured in each pass. So a deferred icon at any depth that resolves, or
     * a theme change, gives the new size.
     */
    private val content =
        object : LayerContent {
            override fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions = pass.measureIcon(renderer, scaling)

            override fun hasNonRelativeScale(pass: MeasurePass): Boolean = pass.iconHasNonRelativeScale(renderer)
        }

    override val layout: LayerLayout = applyLayout(layer.modifier, content)

    override fun render(paintingContext: LayerPaintingContext) {
        render(paintingContext, MeasurePass())
    }

    @ApiStatus.Internal
    override fun render(paintingContext: LayerPaintingContext, pass: MeasurePass) {
        val placement = layout.placement(paintingContext, pass)
        val nestedLayerContext =
            paintingContext.createNestedLayer(placement.bounds.x, placement.bounds.y, null, null, placement, alpha = layout.alpha)
        paintingContext.withClip(placement.clip) { pass.renderIcon(renderer, nestedLayerContext) }
    }
}
