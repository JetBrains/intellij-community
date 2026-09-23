// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing

import org.jetbrains.compose.swing.foundation.layout.Constrainable
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.constrainHeight
import org.jetbrains.compose.swing.foundation.layout.constrainWidth
import javax.swing.JPanel

internal class WrappingPanel(
  private val naturalWidth: Int,
  private val heightForWidth: (Int) -> Int,
) : JPanel(), Constrainable {
  override var constrainedWidth: Int = 0
    private set
  override var constrainedHeight: Int = 0
    private set

  override fun measure(constraints: Constraints) {
    constrainedWidth = if (constraints.hasFixedWidth) constraints.minWidth else constraints.constrainWidth(naturalWidth)
    constrainedHeight = constraints.constrainHeight(heightForWidth(constrainedWidth))
  }

  override fun minIntrinsicWidth(height: Int): Int = 0
  override fun maxIntrinsicWidth(height: Int): Int = naturalWidth
  override fun minIntrinsicHeight(width: Int): Int = 0
  override fun maxIntrinsicHeight(width: Int): Int = heightForWidth(if (width == Constraints.Infinity) naturalWidth else width)
}
