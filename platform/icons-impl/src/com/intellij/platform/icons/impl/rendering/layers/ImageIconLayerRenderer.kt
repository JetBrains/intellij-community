// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.design.dp
import com.intellij.platform.icons.impl.layers.ImageIconLayer
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.layers.IconLayer
import com.intellij.platform.icons.rendering.ImageResource
import com.intellij.platform.icons.rendering.LayerPaintingContext
import org.jetbrains.annotations.ApiStatus

class ImageIconLayerRenderer(
    override val layer: ImageIconLayer,
    override val renderingContext: DefaultRenderingContext,
) : BaseImageIconLayerRenderer() {
    override var image: ImageResource =
        renderingContext.imageResource(layer.loader, layer.generateImageModifiers(renderingContext))
    override var layout: LayerLayout = applyLayout(image)
}

abstract class BaseImageIconLayerRenderer : IconLayerRenderer {
    abstract var image: ImageResource
    abstract val layer: IconLayer
    protected abstract val renderingContext: DefaultRenderingContext

    protected fun applyLayout(currentImage: ImageResource): LayerLayout {
        val w = (currentImage.width ?: 16).dp
        val h = (currentImage.height ?: 16).dp
        return applyLayout(layer.modifier, w.compoundSize(), h.compoundSize())
    }

    final override fun render(paintingContext: LayerPaintingContext) {
        render(paintingContext, MeasurePass())
    }

    /**
     * Draws the image at its draw bounds. A fill clips the image to its layout box. The parent renderers call only this
     * overload, so a subclass cannot override either [render]. It prepares the image in [beforeRender].
     */
    @ApiStatus.Internal
    final override fun render(paintingContext: LayerPaintingContext, pass: MeasurePass) {
        beforeRender()
        val currentImage = image
        val placement = layout.placement(paintingContext, pass)
        paintingContext.withClip(placement.clip) {
            paintingContext.drawImage(
                currentImage,
                placement.bounds.x,
                placement.bounds.y,
                placement.bounds.width,
                placement.bounds.height,
                alpha = layout.alpha,
            )
        }
    }

    /** Updates [image] and the layout before each render. The default does nothing. */
    @ApiStatus.Internal
    protected open fun beforeRender() {
    }
}
