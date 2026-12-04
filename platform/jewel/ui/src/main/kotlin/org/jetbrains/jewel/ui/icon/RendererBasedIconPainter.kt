// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.unit.Constraints
import com.intellij.platform.icons.impl.rendering.ResolvedScalingContext
import com.intellij.platform.icons.impl.rendering.resolve
import com.intellij.platform.icons.rendering.IconRenderer
import com.intellij.platform.icons.rendering.MutableIconUpdateFlow
import com.intellij.platform.icons.scale.IconScale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.foundation.InternalJewelApi

/**
 * The zoom that `LocalDensity` contains. The IntelliJ bridge multiplies the density by the IDE zoom and provides that
 * zoom here. An icon of the icon pipeline then renders at the density without the zoom, with the zoom as the scale of
 * its context, as a Swing icon does. So a size in logical pixels that already contains the zoom, such as the size of a
 * legacy Swing icon, does not get the zoom two times. Without a zoom in the density, the value is 1.
 */
@InternalJewelApi
@get:ApiStatus.Internal
public val LocalIconZoom: ProvidableCompositionLocal<Float> = staticCompositionLocalOf { 1f }

/** Renders [renderer] at [density]. The density contains [zoom], see [LocalIconZoom]. */
internal fun Modifier.iconRender(
    renderer: IconRenderer,
    density: Float,
    scale: IconScale? = null,
    updateFlow: MutableIconUpdateFlow,
    zoom: Float = 1f,
): Modifier = this then IconRenderNodeElement(renderer, density, scale, updateFlow, zoom)

private data class IconRenderNodeElement(
    val renderer: IconRenderer,
    val density: Float,
    val scale: IconScale?,
    val updateFlow: MutableIconUpdateFlow,
    val zoom: Float,
) : ModifierNodeElement<IconRenderNode>() {
    override fun create() = IconRenderNode(renderer, density, scale, updateFlow, zoom)

    override fun update(node: IconRenderNode) {
        node.renderer = renderer
        node.density = density
        node.scale = scale
        node.updateFlow = updateFlow
        node.zoom = zoom
    }
}

private class IconRenderNode(
    var renderer: IconRenderer,
    var density: Float,
    var scale: IconScale?,
    var updateFlow: MutableIconUpdateFlow,
    var zoom: Float,
) : Modifier.Node(), DrawModifierNode, LayoutModifierNode {

    private var job: Job? = null

    override fun onAttach() {
        job = coroutineScope.launch { updateFlow.collect { onIconUpdate() } }
    }

    /**
     * An update can change the size of the icon at any depth, for example a theme change or a resolved deferred icon.
     * So the node measures and draws again on each update.
     */
    private fun onIconUpdate() {
        invalidateMeasurement()
        invalidateDraw()
    }

    override fun onDetach() {
        job?.cancel()
        job = null
    }

    /**
     * The scaling of the icon. The density contains [zoom], so the renderer gets the density without it and the zoom as
     * its context scale, as a Swing renderer does. A zoom that is not positive counts as 1.
     */
    private fun resolveScaling(): ResolvedScalingContext =
        if (zoom > 0f && zoom != 1f) renderer.resolve(density / zoom, scale, zoom) else renderer.resolve(density, scale)

    private var layerPaint: Paint? = null

    private fun obtainPaint(): Paint {
        var target = layerPaint
        if (target == null) {
            target = Paint()
            layerPaint = target
        }
        return target
    }

    /** Draws the icon clipped to its size, as the image of a Swing icon clips it. A fill centers its content. */
    override fun ContentDrawScope.draw() {
        val resolvedScaling = resolveScaling()
        val paintingContext =
            ComposeLayerPaintingContext(
                this,
                offsetX = resolvedScaling.drawOffsetX,
                offsetY = resolvedScaling.drawOffsetY,
                scaling = resolvedScaling.context,
            )
        val layerRect = Rect(Offset.Zero, Size(size.width, size.height))
        clipRect(0f, 0f, size.width, size.height) {
            drawIntoCanvas { canvas ->
                canvas.withSaveLayer(layerRect, obtainPaint()) { renderer.render(paintingContext) }
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val expected = resolveScaling().finalDimensions
        val wrappedConstraints =
            Constraints(
                minWidth = expected.width,
                minHeight = expected.height,
                maxWidth = expected.width,
                maxHeight = expected.height,
            )
        val placeable = measurable.measure(wrappedConstraints)
        return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }
}
