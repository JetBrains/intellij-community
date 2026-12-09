// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.skeleton.layout.components

import java.awt.Rectangle

internal enum class Layout { HORIZONTAL, VERTICAL }

internal enum class Side { LEFT, RIGHT }

internal class Padding(
  top: Int = 0,
  left: Int = 0,
  bottom: Int = 0,
  right: Int = 0,
  private val borderSide: Side? = null,
) {
  val topInset: Int = top
  val leftInset: Int = left + if (borderSide == Side.LEFT) 1 else 0
  private val rightInset: Int = right + if (borderSide == Side.RIGHT) 1 else 0
  val horizontal: Int = leftInset + rightInset
  val vertical: Int = top + bottom

  fun contentWidth(width: Int, x: Int = leftInset): Int {
    return (width - rightInset - x).coerceAtLeast(0)
  }

  fun contentHeight(height: Int): Int {
    return (height - vertical).coerceAtLeast(0)
  }

  /**
   * Adds the border of a panel with the [bounds] to [shapes]. The border shows only inside [clip].
   */
  fun addBorder(shapes: EditorSkeletonShapes.Builder, bounds: Rectangle, clip: Rectangle) {
    val border = when (borderSide) {
      Side.LEFT -> Rectangle(bounds.x, bounds.y, 1, bounds.height)
      Side.RIGHT -> Rectangle(bounds.x + bounds.width - 1, bounds.y, 1, bounds.height)
      null -> return
    }
    shapes.add(border, border, clip)
  }
}
