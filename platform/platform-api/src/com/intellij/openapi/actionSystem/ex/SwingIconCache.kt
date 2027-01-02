// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.actionSystem.ex

import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.swing.createSwingIcon
import com.intellij.ui.JBColor
import com.intellij.util.ui.GrayFilter
import org.jetbrains.annotations.ApiStatus
import javax.swing.Icon

/**
 * This class holds the Swing icons of one icon descriptor. A component keeps one instance and calls [update] on each update.
 *
 * A Swing icon has no `equals`. A component that builds a new icon on every update fires property changes and repaints.
 * [update] keeps the same icons while the descriptor and the theme stay the same.
 *
 * The cache key is the descriptor, the theme and the values of the gray filter. A theme change builds new icons, because an icon keeps the theme of its first paint.
 * A change of the gray filter builds new icons too, because the disabled icon has the values of the filter.
 *
 * Use this class on the EDT only. [disabled] is built on first read, and it reads the theme at that time.
 * A theme change before the first read is harmless. The next [update] call sees the new theme and builds the icons again.
 */
@ApiStatus.Internal
class SwingIconCache {
  private var descriptor: IconDescriptor? = null
  private var bright = JBColor.isBright()
  private var grayFilter = ActionIconDescriptors.grayFilter()
  private var disabledIcon: Icon? = null

  /** The Swing icon of the descriptor. It is `null` while the cache has no descriptor. */
  var icon: Icon? = null
    private set

  /** The disabled Swing icon of the descriptor. It is `null` while the cache has no descriptor. The cache builds it on first read. */
  val disabled: Icon?
    get() {
      val descriptor = descriptor ?: return null
      return disabledIcon ?: ActionIconDescriptors.disabled(descriptor, grayFilter).createSwingIcon().also { disabledIcon = it }
    }

  /**
   * Sets the descriptor of the cache.
   * The cache keeps the current icons when the descriptor is equal and the theme is the same.
   * Otherwise, it builds the icons again. A `null` descriptor clears the icons.
   * The disabled icon uses [grayFilter]. The default is the gray filter of the look and feel.
   */
  @JvmOverloads
  fun update(descriptor: IconDescriptor?, grayFilter: GrayFilter = ActionIconDescriptors.grayFilter()) {
    val bright = JBColor.isBright()
    if (descriptor == this.descriptor && bright == this.bright && grayFilter.values() == this.grayFilter.values()) return
    this.descriptor = descriptor
    this.bright = bright
    this.grayFilter = grayFilter
    icon = descriptor?.createSwingIcon()
    disabledIcon = null
  }

  private fun GrayFilter.values(): GrayFilterValues = GrayFilterValues(brightness, contrast, alpha)

  private data class GrayFilterValues(val brightness: Int, val contrast: Int, val alpha: Int)
}
