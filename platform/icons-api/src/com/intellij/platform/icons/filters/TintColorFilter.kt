// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.filters

import com.intellij.platform.icons.IconManager
import com.intellij.platform.icons.design.BlendMode
import com.intellij.platform.icons.design.Color

/**
 * A tint of the icon by [color] with [blendMode].
 *
 * Each mode except [BlendMode.SrcIn] blends as CSS does, with the blend functions of W3C "Compositing and Blending
 * Level 1". The pixel of the icon is the backdrop and [color] is the source. The alpha of [color] mixes the blend result
 * with the pixel color. The result keeps the alpha of the icon. A semi-transparent pixel gets the same color as an
 * opaque pixel of the same color.
 *
 * [BlendMode.SrcIn] gives [color]. The alpha of the result is the alpha of the icon times the alpha of [color].
 *
 * A transparent pixel stays transparent in all modes.
 */
fun ColorFilter.Companion.tint(color: Color, blendMode: BlendMode = BlendMode.SrcIn): ColorFilter =
    IconManager.colorFilters().tintColor(color, blendMode)

/** The same tint as [ColorFilter.tint]. A transparent pixel stays transparent in all modes. */
@Deprecated("Use ColorFilter.tint(color, blendMode)", replaceWith = ReplaceWith("tintColorFilter(color, blendMode)"))
fun tintColorFilter(color: Color, blendMode: BlendMode = BlendMode.SrcIn): ColorFilter = ColorFilter.tint(color, blendMode)
