// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.caret.model

import com.intellij.openapi.editor.Caret
import java.awt.geom.Point2D
import kotlin.math.max

internal class CaretRectangle private constructor(
  val x: Double,
  val y: Double,
  val targetX: Double, // the x where the caret stops, the place of the character under the caret
  val targetY: Double, // the y where the caret stops
  rawWidth: Float,
  val caret: Caret?,
  val isRtl: Boolean,
  val headroom: Int, // the headroom of the caret line, which the caret spans
  val footroom: Int, // the footroom of the caret line, which the caret spans
) {
  val width: Float = max(rawWidth, MIN_WIDTH)

  /**
   * Identifies the pixels this rectangle covers. Two rectangles with the same content hash paint the same, so the
   * animation cache can reuse the content it already holds for one of them.
   */
  val contentHash: Int
    get() {
      var hash = x.hashCode()
      hash = hash * 31 + y.hashCode()
      hash = hash * 31 + width.hashCode()
      hash = hash * 31 + headroom
      hash = hash * 31 + footroom
      return hash
    }

  override fun toString(): String {
    return "CaretRectangle(x=$x, y=$y, targetX=$targetX, targetY=$targetY, width=$width, " +
           "caret=$caret, isRtl=$isRtl, headroom=$headroom, footroom=$footroom)"
  }

  companion object {
    @JvmField
    val PLACEHOLDER: CaretRectangle = CaretRectangle(
      x = 0.0,
      y = 0.0,
      targetX = 0.0,
      targetY = 0.0,
      rawWidth = 0f,
      caret = null,
      isRtl = false,
      headroom = 0,
      footroom = 0,
    )

    internal fun at(
      position: Point2D,
      targetX: Double,
      targetY: Double,
      width: Float,
      caret: Caret?,
      isRtl: Boolean,
      headroom: Int,
      footroom: Int,
    ): CaretRectangle {
      return CaretRectangle(
        x = position.x,
        y = position.y,
        targetX = targetX,
        targetY = targetY,
        rawWidth = width,
        caret = caret,
        isRtl = isRtl,
        headroom = headroom,
        footroom = footroom,
      )
    }

    /**
     * Narrower carets are hard to hit with the eye, so a thin one is padded out to this width.
     */
    private const val MIN_WIDTH = 2f
  }
}
