// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.actionSystem.ex

import com.intellij.openapi.actionSystem.ExperimentalIconRendering
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.iconDescriptor
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.grayFilter
import com.intellij.util.ui.GrayFilter
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus

/**
 * Icon states of an action [Presentation] for the experimental icons pipeline. Call these functions only while
 * [ExperimentalIconRendering.isEnabled] is true.
 */
@ApiStatus.Internal
object ActionIconDescriptors {
  /**
   * The descriptor to render for [presentation].
   *
   * @return the descriptor of [presentation]. When only a legacy icon is set, it is the descriptor that [Presentation] bridges from that icon.
   * It is `null` when [presentation] has no icon.
   */
  @JvmStatic
  fun effective(presentation: Presentation): IconDescriptor? = presentation.iconDescriptor

  /**
   * The disabled variant of [base]. It has the same pixels as `IconLoader.getDisabledIcon` gives for the legacy icon with [grayFilter].
   * The default [grayFilter] is the gray filter of the look and feel. Build the variant again after a theme change.
   */
  @JvmStatic
  @JvmOverloads
  fun disabled(base: IconDescriptor, grayFilter: GrayFilter = grayFilter()): IconDescriptor =
    iconDescriptor { icon(base, IconModifier.grayFilter(grayFilter.brightness, grayFilter.contrast, grayFilter.alpha)) }

  /** The gray filter of the look and feel, [UIUtil.getGrayFilter]. */
  @JvmStatic
  fun grayFilter(): GrayFilter = UIUtil.getGrayFilter() as GrayFilter
}
