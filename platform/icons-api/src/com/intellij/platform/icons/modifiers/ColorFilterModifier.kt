// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.modifiers

import com.intellij.platform.icons.IconManager
import com.intellij.platform.icons.design.BlendMode
import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.filters.ColorFilter
import com.intellij.platform.icons.filters.tintColorFilter

fun IconModifier.colorFilter(colorFilter: ColorFilter): IconModifier =
    this then IconManager.modifiers().colorFilter(colorFilter)

/**
 * Tints the icon by [color] with [blendMode], see [com.intellij.platform.icons.filters.tint]. Each mode except
 * [BlendMode.SrcIn] keeps the alpha of the icon. [BlendMode.SrcIn] gives the alpha of the icon times the alpha of
 * [color]. A transparent pixel stays transparent in all modes.
 */
fun IconModifier.tintColor(color: Color, blendMode: BlendMode): IconModifier =
    colorFilter(tintColorFilter(color, blendMode))
