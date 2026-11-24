// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering

import com.intellij.platform.icons.DeferredIconDescriptor
import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.impl.DefaultDeferredIconDescriptor
import com.intellij.platform.icons.impl.DefaultIconManager
import com.intellij.platform.icons.impl.DeferredIconEventHandler
import com.intellij.platform.icons.impl.rendering.debug.IconRenderDebugger
import com.intellij.platform.icons.impl.rendering.layers.MeasurePass
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.IconRenderer
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.RenderingContext
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.rendering.createRenderer
import org.jetbrains.annotations.ApiStatus

internal class DefaultDeferredIconRenderer(
  override val iconDescriptor: DefaultDeferredIconDescriptor,
  val renderingContext: RenderingContext,
) : IconRenderer, DeferredIconEventHandler {
    private var isDone = false
    @Volatile
    private var renderer = iconDescriptor.placeholder?.createRenderer(renderingContext)

    /** The renderer of the placeholder, or of the resolved icon when it is done. */
    internal val currentRenderer: IconRenderer?
        get() = renderer

    override fun whenDone(deferredIcon: DeferredIconDescriptor, resolvedIconDescriptor: IconDescriptor) {
        renderer = resolvedIconDescriptor.createRenderer(renderingContext)
        isDone = true
        renderingContext.updateFlow.triggerUpdate()
    }

    @ApiStatus.Internal
    override fun render(paintingContext: LayerPaintingContext) {
        render(paintingContext, MeasurePass())
    }

    /** Renders the renderer that [pass] reads, so the paint and the measure of one pass use the same renderer. */
    internal fun render(paintingContext: LayerPaintingContext, pass: MeasurePass) {
        if (!isDone) {
            DefaultIconManager.getDefaultManagerInstance().scheduleEvaluation(iconDescriptor)
        }
        val delegate = pass.currentRenderer(this)
        if (IconRenderDebugger.isActive) {
            // the delegate (the placeholder or the resolved icon renderer) is traced as a child of this renderer
            IconRenderDebugger.traceRender(this, paintingContext, measure(paintingContext.scaling, pass)) {
                pass.renderIcon(delegate, paintingContext)
            }
        }
        else {
            pass.renderIcon(delegate, paintingContext)
        }
    }

    @ApiStatus.Internal
    override fun calculateUsedDimensions(scaling: ScalingContext): Dimensions = measure(scaling, MeasurePass())

    /** The size of the renderer that [pass] reads. */
    internal fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions =
        pass.measureIcon(pass.currentRenderer(this), scaling)
}
