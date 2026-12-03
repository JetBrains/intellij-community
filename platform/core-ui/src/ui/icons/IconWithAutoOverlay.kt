@file:ApiStatus.Experimental
// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.icons

import com.intellij.ui.IconManager
import com.intellij.ui.LayeredIcon
import com.intellij.util.IconUtil
import org.jetbrains.annotations.ApiStatus
import java.awt.Component
import java.awt.Graphics
import java.awt.Shape
import java.awt.geom.AffineTransform
import javax.swing.Icon

/**
 * Creates and returns a new icon created by overlaying `overlayIcon` on top of `mainIcon`.
 *
 * The overlay icon can be smaller than the main icon.
 * The `options` tell which corner of the main icon receives the overlay icon.
 * If the overlay icon is larger than the main icon in one dimension, both icons align at the start of that dimension.
 *
 * The overlay icon must be backed by an SVG file for automatic shape computation to work.
 * If it's not the case, an `IllegalArgumentException` is thrown.
 */
@ApiStatus.Experimental
@JvmOverloads
fun iconWithOverlay(mainIcon: Icon, overlayIcon: Icon, options: OverlayIconOptions = OverlayIconOptions.bottomRight()): Icon {
  return IconManager.getInstance().createIconWithOverlay(mainIcon, overlayIcon, options)
}

/**
 * Use [iconWithOverlay] instead, even in the monorepo.
 * 
 * This is for low-level internal use only, and only exists to reduce the temptation to use the constructor directly.
 */
@ApiStatus.Internal
object IconWithAutoOverlayLowLevelFactory {
  fun createIconWithAutoOverlay(mainIcon: Icon, overlayIcon: Icon, options: OverlayIconOptions): Icon {
    return IconWithAutoOverlay(mainIcon, overlayIcon, options)
  }
}

@ApiStatus.Internal
class IconWithAutoOverlay internal constructor(
  mainIcon: Icon,
  overlayIcon: Icon,
  options: OverlayIconOptions,
) : IconWithOverlay(mainIcon, overlayIcon) {
  val corner: OverlayIconCorner = when (options) {
    is OverlayIconCorner -> options
  }

  init {
    if (overlayIcon !is IconWithShape) {
      throw IllegalArgumentException("The overlayIcon must be an IconWithShape, but got ${overlayIcon.javaClass}: $overlayIcon")
    }
  }

  override fun replaceBy(replacer: IconReplacer): LayeredIcon {
    return IconWithAutoOverlay(replacer.replaceIcon(mainIcon), replacer.replaceIcon(overlayIcon), corner)
  }

  override fun copy(): LayeredIcon {
    return IconWithAutoOverlay(mainIcon, overlayIcon, corner)
  }

  override fun deepCopy(): LayeredIcon {
    return IconWithAutoOverlay(IconUtil.copy(mainIcon, null), IconUtil.copy(overlayIcon, null), corner)
  }

  override fun getOverlayShape(x: Int, y: Int): Shape? {
    val main = mainIcon
    val overlay = overlayIcon
    val shape = (overlay as IconWithShape).getShape() ?: return null
    val dx = x + overlayX(main, overlay)
    val dy = y + overlayY(main, overlay)
    if (dx == 0 && dy == 0) return shape
    return AffineTransform.getTranslateInstance(dx.toDouble(), dy.toDouble()).createTransformedShape(shape)
  }

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    // Each getter scales the icon, so get each icon once.
    val main = mainIcon
    val overlay = overlayIcon
    val overlayX = overlayX(main, overlay)
    val overlayY = overlayY(main, overlay)
    val cutOut = (overlay as IconWithShape).getShape()
    if (cutOut == null) {
      main.paintIcon(c, g, x, y)
      overlay.paintIcon(c, g, x + overlayX, y + overlayY)
    }
    else {
      paintWithCutOut(c, g, x, y, main, overlay, cutOut, overlayX, overlayY)
    }
  }

  private fun overlayX(main: Icon, overlay: Icon): Int = if (corner.isRight) (main.iconWidth - overlay.iconWidth).coerceAtLeast(0) else 0

  private fun overlayY(main: Icon, overlay: Icon): Int = if (corner.isBottom) (main.iconHeight - overlay.iconHeight).coerceAtLeast(0) else 0

  override fun equals(other: Any?): Boolean {
    return super.equals(other) && other is IconWithAutoOverlay && corner == other.corner
  }
}
