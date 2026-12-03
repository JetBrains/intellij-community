// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.icons

import org.jetbrains.annotations.ApiStatus

/**
 * Tells where `com.intellij.ui.icons.iconWithOverlay` puts the overlay icon on the main icon.
 *
 * Get an instance from a factory of the companion object.
 * Instances are immutable and thread-safe.
 */
@ApiStatus.Experimental
@ApiStatus.NonExtendable
sealed interface OverlayIconOptions {
  companion object {
    /**
     * Puts the overlay icon at the top left corner of the main icon.
     */
    @JvmStatic
    fun topLeft(): OverlayIconOptions = OverlayIconCorner.TOP_LEFT

    /**
     * Puts the overlay icon at the top right corner of the main icon.
     */
    @JvmStatic
    fun topRight(): OverlayIconOptions = OverlayIconCorner.TOP_RIGHT

    /**
     * Puts the overlay icon at the bottom left corner of the main icon.
     */
    @JvmStatic
    fun bottomLeft(): OverlayIconOptions = OverlayIconCorner.BOTTOM_LEFT

    /**
     * Puts the overlay icon at the bottom right corner of the main icon.
     */
    @JvmStatic
    fun bottomRight(): OverlayIconOptions = OverlayIconCorner.BOTTOM_RIGHT
  }
}

/**
 * The corner of the main icon that receives the overlay icon.
 */
@ApiStatus.Internal
enum class OverlayIconCorner(val isRight: Boolean, val isBottom: Boolean) : OverlayIconOptions {
  TOP_LEFT(isRight = false, isBottom = false),
  TOP_RIGHT(isRight = true, isBottom = false),
  BOTTOM_LEFT(isRight = false, isBottom = true),
  BOTTOM_RIGHT(isRight = true, isBottom = true),
}
