// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.popup

import org.jetbrains.annotations.ApiStatus
import java.awt.Dimension
import java.awt.LayoutManager
import javax.swing.JPanel

/**
 * The content panel of a popup or a hint that can fit the popup to its content.
 *
 * Without a [contentFitter], the panel is a plain [JPanel].
 * With a [contentFitter], the panel is a validate root, so a layout change in the content revalidates up to this panel.
 * When the showing panel validates and the preferred size of its layout is not the size of the last fit, the panel calls [contentFitter] first.
 * The panel ignores a preferred size set on it, because a popup sets the size it shows at as the preferred size of its content panel.
 * The fitter gives the popup its new size by the rules of that popup, for example the user resizing, the maximum height and the screen.
 * The panel then lays out the content at the new size, so the content shows no frame at the old size.
 */
@ApiStatus.Internal
open class ContentFittingPanel(layout: LayoutManager) : JPanel(layout) {
  private var fittedSize: Dimension? = null

  var contentFitter: Runnable? = null
    set(value) {
      field = value
      fittedSize = null
    }

  override fun isValidateRoot(): Boolean = contentFitter != null || super.isValidateRoot()

  override fun validate() {
    val fitter = contentFitter
    if (fitter != null && !isValid && isShowing) {
      val size = layout?.preferredLayoutSize(this) ?: preferredSize
      if (size != fittedSize) {
        fittedSize = size
        fitter.run()
      }
    }
    super.validate()
  }
}
