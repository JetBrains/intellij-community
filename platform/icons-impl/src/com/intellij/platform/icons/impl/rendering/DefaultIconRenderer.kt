// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering

import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.impl.DefaultLayeredIconDescriptor
import com.intellij.platform.icons.impl.rendering.debug.IconRenderDebugger
import com.intellij.platform.icons.impl.rendering.layers.IconLayerManager
import com.intellij.platform.icons.impl.rendering.layers.IconLayerRenderer
import com.intellij.platform.icons.impl.rendering.layers.MeasurePass
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.IconRenderer
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.RenderingContext
import com.intellij.platform.icons.rendering.ScalingContext
import org.jetbrains.annotations.ApiStatus

class DefaultIconRenderer(val iconInstance: DefaultLayeredIconDescriptor, private val context: RenderingContext) : IconRenderer {
    override val iconDescriptor: IconDescriptor = iconInstance

    /** The rendering context of this renderer: the caller modifiers and the theme. Debugging tools read it. */
    @get:ApiStatus.Internal
    val renderingContext: RenderingContext
        get() = context
    private var lastThemeDigest: String = context.theme.digest()
    private var layerRenderers = createRenderers()

    private fun createRenderers(): List<IconLayerRenderer> {
        val manager = IconLayerManager.getInstance()
        return iconInstance.layers.map { manager.createRenderer(it, context) }
    }

    override fun render(paintingContext: LayerPaintingContext) {
        render(paintingContext, MeasurePass())
    }

    /** Renders the layers in [pass], so they paint the sizes that the pass measures. */
    internal fun render(paintingContext: LayerPaintingContext, pass: MeasurePass) {
        val renderers = layers()
        val usedDimensions = usedDimensions(renderers, paintingContext.scaling, pass)
        if (IconRenderDebugger.isActive) {
            IconRenderDebugger.traceRender(this, paintingContext, usedDimensions) {
                renderLayers(renderers, paintingContext, usedDimensions, pass)
            }
        }
        else {
            renderLayers(renderers, paintingContext, usedDimensions, pass)
        }
    }

    private fun renderLayers(
        renderers: List<IconLayerRenderer>,
        paintingContext: LayerPaintingContext,
        usedDimensions: Dimensions,
        pass: MeasurePass,
    ) {
        for (index in renderers.indices) {
            val layer = renderers[index]
            val nested =
                paintingContext.createNestedLayer(slotWidth = usedDimensions.width, slotHeight = usedDimensions.height)
            if (IconRenderDebugger.isActive) {
                IconRenderDebugger.traceLayer(layer, iconInstance.layers.getOrNull(index), nested, pass)
            }
            else {
                layer.render(nested, pass)
            }
        }
    }

    /**
     * The layer renderers for the current theme: they are created again when the theme changed. It runs before each
     * measure too, not only before a paint, because a theme change can change the size.
     */
    private fun layers(): List<IconLayerRenderer> {
        val themeDigest = context.theme.digest()
        if (lastThemeDigest != themeDigest) {
            layerRenderers = createRenderers()
            lastThemeDigest = themeDigest
        }
        return layerRenderers
    }

    override fun calculateUsedDimensions(scaling: ScalingContext): Dimensions = measure(scaling, MeasurePass())

    /** The size of the icon in [scaling], in [pass]: the largest space that a layer takes. */
    internal fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions = usedDimensions(layers(), scaling, pass)

    /** Whether a layer has a scale with `relative = false`, at any depth. */
    internal fun hasNonRelativeScale(pass: MeasurePass): Boolean = layers().any { it.layout.hasNonRelativeScale(pass) }

    private fun usedDimensions(renderers: List<IconLayerRenderer>, scaling: ScalingContext, pass: MeasurePass): Dimensions {
        var width = 0
        var height = 0
        for (layer in renderers) {
            val dimensions = layer.layout.measure(scaling, pass).consumed
            if (dimensions.width > width) {
                width = dimensions.width
            }
            if (dimensions.height > height) {
                height = dimensions.height
            }
        }
        return Dimensions(width, height)
    }
}
