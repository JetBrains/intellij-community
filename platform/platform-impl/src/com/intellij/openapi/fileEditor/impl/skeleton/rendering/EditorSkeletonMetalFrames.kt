// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.skeleton.rendering

import com.intellij.ui.Gray
import com.intellij.ui.paint.use
import com.intellij.ui.paint.useCopy
import com.intellij.util.ui.ImageUtil
import sun.awt.SunToolkit
import java.awt.AlphaComposite
import java.awt.Graphics2D
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.Transparency
import java.awt.image.VolatileImage
import kotlin.math.nextDown

/**
 * Renders the frames of one [EditorSkeletonDirectRenderer] on the Metal pipeline. It works around JBR-10960.
 * On the screen, a frame looks like a frame of [EditorSkeletonFrames.paint], within one level of each color channel.
 * The operations of a window on another screen do not change the frame.
 *
 * After the fix of JBR-10960, delete this file and the four places marked with JBR-10960:
 * - the field `metalFrames` of [EditorSkeletonDirectRenderer],
 * - its call in `releaseBackBuffer`,
 * - the `if` block in `paintBuffer`,
 * - the last sentence of the KDoc of [EditorSkeletonFrames.paint].
 *
 * Only [EditorSkeletonRenderThread] uses an instance.
 */
internal class EditorSkeletonMetalFrames(private val frames: EditorSkeletonFrames) {
  private var mask: VolatileImage? = null // the blocks in white on a transparent background
  private var maskSize: FrameSize? = null // null while the mask has no complete contents
  private var waitingSize: FrameSize? = null // a new size that has no mask yet
  private var waitingSinceNanos = 0L // the time when waitingSize appeared
  private var buffer: VolatileImage? = null

  /**
   * Renders the frame of [target] with [colors] and returns the image to draw at the origin of [target] with [AlphaComposite.Src].
   * The image is one pixel wider and higher than the frame.
   * Returns `null` while the frame has no mask, and then Swing must paint the frame.
   * The mask of a new size comes only after the size holds for [MASK_DELAY_NANOS], so that a resize does not build a mask for each step.
   */
  fun render(target: EditorSkeletonWindowTarget, colors: SkeletonFrameColor): VolatileImage? {
    val size = FrameSize(
      width = target.width,
      height = target.height,
      scale = target.scale,
      graphicsConfiguration = target.graphicsConfiguration,
    )
    val mask = maskOf(size, System.nanoTime()) ?: return null
    val buffer = bufferOf(size)
    buffer.createGraphics().use { g ->
      paintFrame(
        g,
        mask,
        size,
        colors,
      )
    }
    if (mask.contentsLost()) {
      return null
    }
    return buffer
  }

  /**
   * Frees the images. The next call of [render] creates new ones.
   */
  fun release() {
    mask?.flush()
    mask = null
    maskSize = null
    waitingSize = null
    buffer?.flush()
    buffer = null
  }

  private fun maskOf(size: FrameSize, nowNanos: Long): VolatileImage? {
    val current = mask
    if (current != null && size == maskSize) {
      val state = current.validate(size.graphicsConfiguration)
      if (state == VolatileImage.IMAGE_OK) {
        return current
      }
      if (state == VolatileImage.IMAGE_RESTORED) {
        paintMask(current, size)
        return current
      }
    }
    if (maskSize != null && size != maskSize) {
      if (size != waitingSize) {
        waitingSize = size
        waitingSinceNanos = nowNanos
        return null
      }
      if (nowNanos - waitingSinceNanos < MASK_DELAY_NANOS) {
        return null
      }
    }
    current?.flush()
    val created = size.createImage()
    mask = created
    maskSize = null
    paintMask(created, size)
    maskSize = size
    waitingSize = null
    return created
  }

  private fun bufferOf(size: FrameSize): VolatileImage {
    val current = buffer
    if (current != null &&
        current.width == size.width + 1 &&
        current.height == size.height + 1 &&
        ImageUtil.isVolatileImageValid(current, size.graphicsConfiguration)) {
      return current
    }
    current?.flush()
    val created = size.createImage()
    buffer = created
    return created
  }

  /**
   * Paints the blocks of a frame of [size] into the frame area of [mask] in white on a transparent background.
   * Keep only fills of [mask] inside the AWT lock: a software loop of an image operation there can deadlock.
   */
  @Suppress("JAVA_MODULE_DOES_NOT_EXPORT_PACKAGE") // the IDE opens java.desktop/sun.awt at run time, see OpenedPackages.txt
  private fun paintMask(mask: VolatileImage, size: FrameSize) {
    mask.createGraphics().use { g ->
      g.clipRect(
        0,
        0,
        size.width,
        size.height,
      )
      SunToolkit.awtLock()
      try {
        g.composite = newSrcComposite()
        g.color = Gray.TRANSPARENT
        g.fillRect(
          0,
          0,
          size.width,
          size.height,
        )
        frames.paint(
          g,
          size.width,
          size.height,
          size.scale,
          MASK_COLORS,
        )
      } finally {
        SunToolkit.awtUnlock()
      }
    }
  }

  private fun paintFrame(
    g: Graphics2D,
    mask: VolatileImage,
    size: FrameSize,
    colors: SkeletonFrameColor,
  ) {
    g.useCopy { copy ->
      copy.clipRect(
        0,
        0,
        size.width,
        size.height,
      )
      copy.composite = newSrcComposite()
      copy.drawImage(
        mask,
        0,
        0,
        null,
      )
    }
    g.useCopy { tint ->
      tint.composite = AlphaComposite.SrcIn
      tint.color = colors.blocks
      tint.fillRect(
        0,
        0,
        size.width + 1,
        size.height + 1,
      )
    }
    g.useCopy { background ->
      background.clipRect(
        0,
        0,
        size.width + 1,
        size.height,
      )
      background.composite = AlphaComposite.DstOver
      background.color = colors.background
      background.fillRect(
        0,
        0,
        size.width + 1,
        size.height,
      )
    }
  }

  private data class FrameSize(
    val width: Int,
    val height: Int,
    val scale: Float,
    val graphicsConfiguration: GraphicsConfiguration,
  ) {
    fun createImage(): VolatileImage {
      return graphicsConfiguration.createCompatibleVolatileImage(width + 1, height + 1, Transparency.TRANSLUCENT)
    }
  }

  companion object {
    /**
     * `true` when the JVM renders with the Metal pipeline, the only pipeline with JBR-10960.
     * The value does not change, because the JVM selects the pipeline once.
     */
    val isNeeded: Boolean = isMetalPipeline()
  }
}

private fun isMetalPipeline(): Boolean {
  if (GraphicsEnvironment.isHeadless()) {
    return false
  }
  val configuration = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
  return configuration.javaClass.name == METAL_GRAPHICS_CONFIGURATION
}

/**
 * Returns a new composite instance on each call. It draws like [AlphaComposite.Src].
 */
private fun newSrcComposite(): AlphaComposite {
  return AlphaComposite.getInstance(AlphaComposite.SRC, 1f.nextDown())
}

private const val MASK_DELAY_NANOS = 100_000_000L

private const val METAL_GRAPHICS_CONFIGURATION = "sun.java2d.metal.MTLGraphicsConfig"

private val MASK_COLORS = SkeletonFrameColor(background = Gray.TRANSPARENT, blocks = Gray._255)
