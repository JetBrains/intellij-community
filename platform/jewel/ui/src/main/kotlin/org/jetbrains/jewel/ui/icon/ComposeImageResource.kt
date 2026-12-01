// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import com.intellij.platform.icons.rendering.ImageModifiers
import com.intellij.platform.icons.rendering.ImageResource

/**
 * An image that [ComposeImageResourceProvider] loaded. [ComposeLayerPaintingContext] paints it with the color filter of
 * [modifiers] when the paint gives no other color filter.
 */
internal interface ComposeImageResource : ImageResource {
    /** The image modifiers of the load, or `null` for none. */
    val modifiers: ImageModifiers?
}
