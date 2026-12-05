// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.impl.layers.LayoutIconLayer
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.impl.rendering.debug.IconRenderDebugger
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.ScalingContext
import org.jetbrains.annotations.ApiStatus

class LayoutIconLayerRenderer(private val layoutLayer: LayoutIconLayer, renderingContext: DefaultRenderingContext) :
    IconLayerRenderer {
    private val currentContext = renderingContext.adjustTo(layoutLayer)
    private val nestedRenderers = createNestedRenderers(layoutLayer)

    private fun createNestedRenderers(layer: LayoutIconLayer): List<IconLayerRenderer> =
        IconLayerManager.createRenderers(layer.nestedLayers, currentContext)

    /**
     * The content of the layer, from the current layouts of the nested layers in each pass. A row sums the widths of its
     * layers and takes the largest height. A column sums the heights, and a box takes the largest width and height.
     */
    private val content =
        object : LayerContent {
            override fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions = measureLayers(scaling, pass)

            override fun hasNonRelativeScale(pass: MeasurePass): Boolean = nestedRenderers.any { it.layout.hasNonRelativeScale(pass) }
        }

    override val layout: LayerLayout = applyLayout(layoutLayer.modifier, content)

    private fun measureLayers(scaling: ScalingContext, pass: MeasurePass): Dimensions {
        var width = 0
        var height = 0
        for (renderer in nestedRenderers) {
            val consumed = renderer.layout.measure(scaling, pass).consumed
            when (layoutLayer.direction) {
                LayoutIconLayer.LayoutDirection.Row -> {
                    width += consumed.width
                    height = maxOf(height, consumed.height)
                }
                LayoutIconLayer.LayoutDirection.Column -> {
                    width = maxOf(width, consumed.width)
                    height += consumed.height
                }
                LayoutIconLayer.LayoutDirection.Box -> {
                    width = maxOf(width, consumed.width)
                    height = maxOf(height, consumed.height)
                }
            }
        }
        return Dimensions(width, height)
    }

    override fun render(paintingContext: LayerPaintingContext) {
        render(paintingContext, MeasurePass())
    }

    @ApiStatus.Internal
    override fun render(paintingContext: LayerPaintingContext, pass: MeasurePass) {
        val base = layout.placement(paintingContext, pass)
        paintingContext.withClip(base.clip) { renderLayers(paintingContext, base, pass) }
    }

    /** Renders the nested layers. Each layer takes the space that [pass] measures for it in its nested context. */
    private fun renderLayers(paintingContext: LayerPaintingContext, base: Placement, pass: MeasurePass) {
        var offset = 0
        for (index in nestedRenderers.indices) {
            val nestedRenderer = nestedRenderers[index]
            val nestedLayerContext =
                when (layoutLayer.direction) {
                    LayoutIconLayer.LayoutDirection.Row ->
                        paintingContext.createNestedLayer(base.bounds.x + offset, base.bounds.y, null, base.bounds.height, base)
                    LayoutIconLayer.LayoutDirection.Column ->
                        paintingContext.createNestedLayer(base.bounds.x, base.bounds.y + offset, base.bounds.width, null, base)
                    LayoutIconLayer.LayoutDirection.Box ->
                        paintingContext.createNestedLayer(base.bounds.x, base.bounds.y, base.bounds.width, base.bounds.height, base)
                }
            if (IconRenderDebugger.isActive) {
                IconRenderDebugger.traceLayer(nestedRenderer, layoutLayer.nestedLayers.getOrNull(index), nestedLayerContext, pass)
            }
            else {
                nestedRenderer.render(nestedLayerContext, pass)
            }
            val consumed = nestedRenderer.layout.measure(nestedLayerContext.scaling, pass).consumed
            when (layoutLayer.direction) {
                LayoutIconLayer.LayoutDirection.Row -> offset += consumed.width
                LayoutIconLayer.LayoutDirection.Column -> offset += consumed.height
                LayoutIconLayer.LayoutDirection.Box -> Unit
            }
        }
    }
}
