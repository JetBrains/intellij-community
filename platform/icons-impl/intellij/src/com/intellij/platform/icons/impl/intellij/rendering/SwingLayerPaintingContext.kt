// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.rendering

import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.design.px
import com.intellij.platform.icons.filters.ColorFilter
import com.intellij.platform.icons.impl.intellij.rendering.images.IntelliJImageResource
import com.intellij.platform.icons.impl.intellij.rendering.images.awtImage
import com.intellij.platform.icons.impl.rendering.DefaultScalingContext
import com.intellij.platform.icons.impl.rendering.nested
import com.intellij.platform.icons.impl.rendering.SizeVariants
import com.intellij.platform.icons.rendering.BitmapImageResource
import com.intellij.platform.icons.rendering.DrawMode
import com.intellij.platform.icons.rendering.ImageResource
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.RescalableImageResource
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.scale.fitArea
import com.intellij.platform.icons.swing.toAwtColor
import com.intellij.ui.scale.JBUIScale
import org.jetbrains.annotations.ApiStatus
import java.awt.AlphaComposite
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Image
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Ellipse2D
import java.awt.geom.Rectangle2D

class SwingLayerPaintingContext(
  val c: Component?,
  val g: Graphics,
  val x: Int,
  val y: Int,
  private val customX: Int? = null,
  private val customY: Int? = null,
  override val slotHeight: Int? = null,
  override val slotWidth: Int? = null,
  private val overrideColorFilter: ColorFilter? = null,
  override val alpha: Float = 1f,
  override val scaling: ScalingContext = DefaultScalingContext(1f, 1f),
) : LayerPaintingContext {
  override val offsetX: Int = customX ?: x
  override val offsetY: Int = customY ?: y

  /**
   * The IDE zoom that the context scale of [scaling] contains. The images take it as the user scale, which selects their
   * size variants. The menu bar icon renders at the user scale 1, without the zoom.
   */
  internal var ideZoom: Float = JBUIScale.scale(1f)

  override fun createNestedLayer(
    x: Int?,
    y: Int?,
    slotWidth: Int?,
    slotHeight: Int?,
    scale: Float,
    alpha: Float,
    overrideColorFilter: ColorFilter?
  ): LayerPaintingContext = createNestedLayer(x, y, slotWidth, slotHeight, scale, 1f, alpha, overrideColorFilter)

  @ApiStatus.Internal
  override fun createNestedLayer(
    x: Int?,
    y: Int?,
    slotWidth: Int?,
    slotHeight: Int?,
    scale: Float,
    wholeIconScale: Float,
    alpha: Float,
    overrideColorFilter: ColorFilter?,
  ): LayerPaintingContext {
    return SwingLayerPaintingContext(
        c,
        g,
        this.x,
        this.y,
        x ?: customX,
        y ?: customY,
        slotHeight,
        slotWidth,
        overrideColorFilter ?: this.overrideColorFilter,
        alpha * this.alpha,
        scaling.nested(scale, wholeIconScale)
    ).also { it.ideZoom = ideZoom }
  }

  /** Clips the graphics to the rectangle while [block] runs, and restores the clip after it. */
  @ApiStatus.Internal
  override fun withClip(x: Int, y: Int, width: Int, height: Int, block: () -> Unit) {
    val previous = g.clip
    try {
      g.clipRect(x, y, width, height)
      block()
    }
    finally {
      g.clip = previous
    }
  }

  override fun drawCircle(color: Color, x: Int, y: Int, radius: Float, alpha: Float, mode: DrawMode) {
    val r = radius.toDouble()
    drawShape(color, Ellipse2D.Double(x - r, y - r, r + r, r + r), alpha, mode)
  }

  override fun drawRect(color: Color, x: Int, y: Int, width: Int, height: Int, alpha: Float, mode: DrawMode) {
    drawShape(color, Rectangle2D.Double(x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble()), alpha, mode)
  }

  @Suppress("unused")
  private fun drawShape(color: Color, shape: Shape, alpha: Float, mode: DrawMode) {
    setDrawingDefaults(alpha)
    if (g is Graphics2D) {
      val oldComposite = g.composite
      val oldPaint = g.paint
      try {
        if (mode == DrawMode.Clear) {
          g.composite = AlphaComposite.Clear
        }
        g.color = color.toAwtColor()
        if (mode == DrawMode.Stroke) {
          g.draw(shape)
        }
        else {
          g.fill(shape)
        }
      }
      finally {
        g.composite = oldComposite
        g.paint = oldPaint
      }
    }
  }

  override fun drawImage(
    image: ImageResource,
    x: Int,
    y: Int,
    width: Int?,
    height: Int?,
    srcX: Int,
    srcY: Int,
    srcWidth: Int?,
    srcHeight: Int?,
    alpha: Float,
    colorFilter: ColorFilter?,
  ) {
    when (image) {
      is BitmapImageResource -> {
        drawImage(image, x, y, width, height, srcX, srcY, srcWidth, srcHeight, alpha, colorFilter)
      }
      is RescalableImageResource -> {
        drawImage(image, x, y, width, height, srcX, srcY, srcWidth, srcHeight, alpha, colorFilter)
      }
    }
  }

  private fun setDrawingDefaults(alpha: Float) {
    if (g !is Graphics2D) return
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    val realAlpha = alpha * this.alpha
    if (realAlpha < 1f) {
      g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, realAlpha)
    }
  }

  private fun drawImage(
    image: RescalableImageResource,
    x: Int,
    y: Int,
    width: Int?,
    height: Int?,
    srcX: Int,
    srcY: Int,
    srcWidth: Int?,
    srcHeight: Int?,
    alpha: Float,
    colorFilter: ColorFilter?,
  ) {
    val realWidth = (width ?: image.width)
    val realHeight = (height ?: image.height)
    if (realWidth == null || realHeight == null) return
    val fit = fitArea(realWidth.px, realHeight.px)
    val swingImage = if (image is IntelliJImageResource) {
      image.scale(scaling.displayDensity, fit, c, SizeVariants.paintedSize(image.width, image.height, realWidth, realHeight, scaling), ideZoom)
    }
    else {
      image.scale(scaling.displayDensity, fit)
    }
    drawImage(swingImage, x, y, width, height, srcX, srcY, srcWidth, srcHeight, alpha, colorFilter)
  }

  private fun drawImage(
    image: BitmapImageResource,
    x: Int,
    y: Int,
    width: Int?,
    height: Int?,
    srcX: Int,
    srcY: Int,
    srcWidth: Int?,
    srcHeight: Int?,
    alpha: Float,
    colorFilter: ColorFilter?,
  ) {
    val swingImage = image.awtImage()

    drawImage(
      swingImage,
      x,
      y,
      width,
      height,
      srcX,
      srcY,
      srcWidth,
      srcHeight,
      alpha,
      colorFilter
    )
  }

  @Suppress("unused")
  private fun drawImage(
    image: Image,
    x: Int,
    y: Int,
    width: Int?,
    height: Int?,
    srcX: Int,
    srcY: Int,
    srcWidth: Int?,
    srcHeight: Int?,
    alpha: Float,
    colorFilter: ColorFilter?,
  ) {
    // TODO apply color filters

    val imageWidth = image.getWidth(null)
    val imageHeight = image.getHeight(null)

    if (imageWidth == 0 || imageHeight == 0) return
    setDrawingDefaults(alpha)
    g.drawImage(
      image,
      x,
      y,
      x + (width ?: imageWidth),
      y + (height ?: imageHeight),
      srcX,
      srcY,
      srcX + (srcWidth ?: imageWidth),
      srcY + (srcHeight ?: imageHeight),
      null,
    )
  }
}