// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.rendering

import com.intellij.platform.icons.scale.IconScale
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface RescalableImageResource : ImageResource {
    /**
     * The image rasterized at [density] with [scale].
     *
     * @param painted the exact logical size that the image is painted at, if the caller knows it, see [PaintedSize]. It
     *   selects a size variant of the image. Without it, the image takes the size from the device pixels.
     */
    fun scale(density: Float, scale: IconScale, painted: PaintedSize? = null): BitmapImageResource

    fun calculateExpectedDimensions(density: Float, scale: IconScale): Bounds
}
