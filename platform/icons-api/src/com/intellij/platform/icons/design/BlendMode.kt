// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.design

/**
 * The blend mode of a tint, see [com.intellij.platform.icons.filters.tint].
 *
 * Each mode except [SrcIn] is the blend function of the same name in W3C "Compositing and Blending Level 1", as CSS
 * uses it. In these modes, the alpha of the tint mixes the blend result with the pixel color, and the result keeps the
 * alpha of the icon. A transparent pixel stays transparent in all modes.
 */
enum class BlendMode {
    /** Paints the tint color. The alpha of the result is the alpha of the icon times the alpha of the tint. */
    SrcIn,
    Hue,
    Saturation,
    Luminosity,
    Color,
    Multiply,
}
