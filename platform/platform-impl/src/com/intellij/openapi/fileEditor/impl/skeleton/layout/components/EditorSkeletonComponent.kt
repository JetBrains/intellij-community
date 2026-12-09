// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.skeleton.layout.components

import java.awt.Rectangle

internal sealed class EditorSkeletonComponent {
  abstract val preferredWidth: Int
  abstract val preferredHeight: Int

  /**
   * Adds the shapes of the component with the bounds [x], [y], [width] and [height] to [shapes].
   * The shapes show only inside [clip], the intersection of the bounds of the ancestors.
   */
  fun addShapes(shapes: EditorSkeletonShapes.Builder, x: Int, y: Int, width: Int, height: Int, clip: Rectangle) {
    if (width <= 0 || height <= 0) {
      return
    }
    val bounds = Rectangle(x, y, width, height)
    if (!clip.intersects(bounds)) {
      return
    }
    addComponentShapes(shapes, bounds, clip)
  }

  protected abstract fun addComponentShapes(shapes: EditorSkeletonShapes.Builder, bounds: Rectangle, clip: Rectangle)
}
