// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.components

import com.intellij.util.ui.ExtendableHTMLViewFactory
import org.jetbrains.annotations.ApiStatus
import java.awt.event.MouseWheelEvent
import javax.swing.JEditorPane

/**
 * A view extension of [JBHtmlPane] that also handles the wheel events of the pane.
 *
 * A [JBHtmlPane] with such an extension in its [JBHtmlPaneConfiguration] receives the wheel events itself. It gives each
 * event to its extensions in their order, and it passes an event that no extension took to its parent.
 */
@ApiStatus.Experimental
interface JBHtmlPaneMouseWheelExtension : ExtendableHTMLViewFactory.Extension {
  /** Returns `true` when the extension took [event] of [pane]. */
  fun handleMouseWheel(pane: JEditorPane, event: MouseWheelEvent): Boolean
}
