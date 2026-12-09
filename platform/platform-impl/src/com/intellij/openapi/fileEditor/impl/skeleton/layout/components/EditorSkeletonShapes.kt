// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.skeleton.layout.components

import com.intellij.ui.paint.useCopy
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.Shape
import java.awt.geom.Path2D

/**
 * The shapes of a skeleton layout of [width] by [height]. The shapes do not change, so any thread can paint them.
 */
internal class EditorSkeletonShapes private constructor(
  val width: Int,
  val height: Int,
  private val unclipped: Path2D,
  private val clipped: List<ClippedShape>,
) {
  /**
   * Fills the shapes into [g] with its current color. Only the part inside the layout shows.
   */
  fun paint(g: Graphics2D) {
    g.useCopy { graphics ->
      graphics.clipRect(0, 0, width, height)
      graphics.fill(unclipped)
      for (shape in clipped) {
        graphics.useCopy { clippedGraphics ->
          clippedGraphics.clip(shape.clip)
          clippedGraphics.fill(shape.shape)
        }
      }
    }
  }

  /**
   * Collects the shapes of a layout of [width] by [height].
   */
  class Builder(private val width: Int, private val height: Int) {
    private val unclipped = Path2D.Float()
    private val clipped = ArrayList<ClippedShape>()

    /**
     * Adds [shape] with the [bounds]. The shape shows only inside [clip].
     */
    fun add(shape: Shape, bounds: Rectangle, clip: Rectangle) {
      if (clip.contains(bounds)) {
        unclipped.append(shape, false)
      } else {
        clipped.add(ClippedShape(shape, clip))
      }
    }

    fun build(): EditorSkeletonShapes {
      return EditorSkeletonShapes(width, height, unclipped, clipped)
    }
  }

  private class ClippedShape(val shape: Shape, val clip: Rectangle)
}
