// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.components

import com.intellij.openapi.util.SystemInfo
import com.intellij.util.ui.JBFont
import org.jetbrains.annotations.ApiStatus
import javax.swing.plaf.ScrollBarUI

/**
 * The thin scroll bar that is shown over a row of tabs when the tabs do not fit.
 *
 * The scroll bar is toggled by [toggle] when the mouse enters or exits the tabs area.
 */
@ApiStatus.Internal
open class TabsScrollBar(orientation: Int) : JBScrollBar(orientation) {
  override fun updateUI() {
    setUI(createTabsScrollBarUI())
    val fontSize = JBFont.labelFontSize()
    setUnitIncrement(fontSize)
    setBlockIncrement(fontSize * 10)
  }

  companion object {
    /** The thickness of the scroll bar, unscaled. */
    const val THICKNESS: Int = 5

    private fun createTabsScrollBarUI(): ScrollBarUI {
      return if (SystemInfo.isMac) {
        TabMacScrollBarUI(thickness = THICKNESS, thicknessMax = THICKNESS, thicknessMin = THICKNESS)
      }
      else {
        TabScrollBarUI(thickness = THICKNESS, thicknessMax = THICKNESS, thicknessMin = THICKNESS)
      }
    }
  }
}
