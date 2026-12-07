// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering.layers

import com.intellij.platform.icons.impl.IconAnimationFrame
import com.intellij.platform.icons.impl.layers.AnimatedIconLayer
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.impl.rendering.debug.IconRenderDebugger
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.RenderingContext
import com.intellij.platform.icons.rendering.ScalingContext
import kotlin.math.cos
import org.jetbrains.annotations.ApiStatus

class AnimatedIconLayerRenderer(
  private val layer: AnimatedIconLayer,
  private val renderingContext: DefaultRenderingContext,
) : IconLayerRenderer {
  private val currentContext = renderingContext.adjustTo(layer)
  private val frameRenderers = createFrameRenderers()
  private var lastFrame = FrameData(-1, 0, 0, 0)

  /** The content of the layer: the largest frame, measured in each pass. */
  private val content = object : LayerContent {
    override fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions = frameRenderers.maxSize { it.measure(scaling, pass) }

    override fun hasNonRelativeScale(pass: MeasurePass): Boolean = frameRenderers.any { it.layout.hasNonRelativeScale(pass) }
  }

  override val layout: LayerLayout = applyLayout(layer.modifier, content)

  private fun createFrameRenderers(): List<AnimatedIconFrameRenderer> {
    val renderers = mutableListOf<AnimatedIconFrameRenderer>()
    for (frame in layer.frames) {
      val base = BaseAnimatedIconFrameRenderer(frame, currentContext)
      if (frame.fadeIn > 0L) {
        renderers.add(FadingAnimatedIconFrameRenderer(base, frame.fadeIn, FadingAnimatedIconFrameRenderer.FadeType.FadeIn))
      }
      if (frame.duration > 0L) {
        renderers.add(base)
      }
      if (frame.fadeOut > 0L) {
        renderers.add(FadingAnimatedIconFrameRenderer(base, frame.fadeOut, FadingAnimatedIconFrameRenderer.FadeType.FadeOut))
      }
    }
    return renderers
  }

  override fun render(paintingContext: LayerPaintingContext) {
    render(paintingContext, MeasurePass())
  }

  @ApiStatus.Internal
  override fun render(paintingContext: LayerPaintingContext, pass: MeasurePass) {
    val placement = layout.placement(paintingContext, pass)
    val nestedLayerApi =
      paintingContext.createNestedLayer(
        placement.bounds.x,
        placement.bounds.y,
        placement.bounds.width,
        placement.bounds.height,
        placement,
      )
    val currentFrameData = calculateAndSetNewFrameData()
    val elapsedTime = System.currentTimeMillis() - currentFrameData.timestamp
    paintingContext.withClip(placement.clip) { frameRenderers[currentFrameData.frame].render(nestedLayerApi, elapsedTime, pass) }
    if (currentFrameData.refreshDuration > 0L) {
      renderingContext.updateFlow.triggerDelayedUpdate(currentFrameData.refreshDuration)
    }
  }

  private fun calculateAndSetNewFrameData(): FrameData {
    val currentLastFrame = lastFrame
    // Handle first frame
    if (currentLastFrame.timestamp == -1L) {
      val remaining = if (frameRenderers.isNotEmpty()) frameRenderers[0].getDuration() else 0L
      val refresh = if (frameRenderers.isNotEmpty()) frameRenderers[0].getRefreshDuration() else 0L
      val newData = FrameData(System.currentTimeMillis(), 0, remaining, refresh)
      lastFrame = newData
      return newData
    }
    // Handle next frame
    val elapsedMillis = System.currentTimeMillis() - lastFrame.timestamp
    if (elapsedMillis > currentLastFrame.remainingDuration) {
      val index = (currentLastFrame.frame + 1) % frameRenderers.size
      val remaining = frameRenderers[index].getDuration()
      val refresh = frameRenderers[index].getRefreshDuration()
      val newData = FrameData(System.currentTimeMillis(), index, remaining, refresh)
      lastFrame = newData
      return newData
    }
    else {
      return lastFrame
    }
  }

  private class FrameData(val timestamp: Long, val frame: Int, val remainingDuration: Long, val refreshDuration: Long)
}

interface AnimatedIconFrameRenderer {
  fun getDuration(): Long
  fun getRefreshDuration(): Long
  val layout: LayerLayout
  fun render(paintingContext: LayerPaintingContext, elapsedMillis: Long)

  /** The space of the frame in [scaling], in [pass]. */
  @ApiStatus.Internal
  fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions = layout.measure(scaling, pass).consumed

  /** Renders the frame in [pass]. A frame that does not override it renders as [render] without a pass. */
  @ApiStatus.Internal
  fun render(paintingContext: LayerPaintingContext, elapsedMillis: Long, pass: MeasurePass): Unit = render(paintingContext, elapsedMillis)
}

private class FadingAnimatedIconFrameRenderer(val base: BaseAnimatedIconFrameRenderer, private val duration: Long, val fadeType: FadeType) : AnimatedIconFrameRenderer {
  override val layout: LayerLayout get() = base.layout

  override fun getDuration(): Long {
    return duration
  }

  override fun getRefreshDuration(): Long {
    return 50 // refresh rate for fading animation
  }

  override fun render(paintingContext: LayerPaintingContext, elapsedMillis: Long) {
    render(paintingContext, elapsedMillis, MeasurePass())
  }

  override fun render(paintingContext: LayerPaintingContext, elapsedMillis: Long, pass: MeasurePass) {
    val alpha = when (fadeType) {
      FadeType.FadeIn -> fadeInAlpha(elapsedMillis, duration)
      FadeType.FadeOut -> fadeOutAlpha(elapsedMillis, duration)
    }
    val nested = paintingContext.createNestedLayer(alpha = alpha)
    base.render(nested, elapsedMillis, pass)
  }

  private fun fadeInAlpha(elapsedMillis: Long, durationMillis: Long): Float {
    if (durationMillis <= 0) return 1f

    val progress = (elapsedMillis.toDouble() / durationMillis).coerceIn(0.0, 1.0)
    return ((1 - cos(Math.PI * progress)) / 2).toFloat()
  }

  private fun fadeOutAlpha(elapsedMillis: Long, durationMillis: Long): Float {
    if (durationMillis <= 0) return 0f

    val progress = (elapsedMillis.toDouble() / durationMillis).coerceIn(0.0, 1.0)
    return ((cos(Math.PI * progress) + 1) / 2).toFloat()
  }

  enum class FadeType { FadeIn, FadeOut }
}

private class BaseAnimatedIconFrameRenderer(val frame: IconAnimationFrame, renderingContext: RenderingContext) :
  AnimatedIconFrameRenderer, LayerContent {
  private val renderers = IconLayerManager.createRenderers(frame.layers, renderingContext)

  override fun getDuration(): Long {
    return frame.duration
  }

  override fun getRefreshDuration(): Long {
    return frame.duration
  }

  /** The layout of the frame. Its content is the largest layer, measured in each pass. */
  override val layout: LayerLayout = contentLayout(this)

  override fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions =
    renderers.maxSize { it.layout.measure(scaling, pass).consumed }

  override fun hasNonRelativeScale(pass: MeasurePass): Boolean = renderers.any { it.layout.hasNonRelativeScale(pass) }

  override fun render(paintingContext: LayerPaintingContext, elapsedMillis: Long) {
    render(paintingContext, elapsedMillis, MeasurePass())
  }

  override fun render(paintingContext: LayerPaintingContext, elapsedMillis: Long, pass: MeasurePass) {
    for (index in renderers.indices) {
      val layer = renderers[index]
      if (IconRenderDebugger.isActive) {
        IconRenderDebugger.traceLayer(layer, frame.layers.getOrNull(index), paintingContext, pass)
      }
      else {
        layer.render(paintingContext, pass)
      }
    }
  }
}

/** The largest width and the largest height of [size] of the items. */
private fun <T> List<T>.maxSize(size: (T) -> Dimensions): Dimensions {
  var width = 0
  var height = 0
  for (item in this) {
    val dimensions = size(item)
    width = maxOf(width, dimensions.width)
    height = maxOf(height, dimensions.height)
  }
  return Dimensions(width, height)
}