// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Composable
import com.intellij.ui.ComponentUtil
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.popup.ContentFittingPanel
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.annotations.SwingComposable
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.layout.ScrollState
import org.jetbrains.compose.swing.components.layout.rememberScrollState
import org.jetbrains.compose.swing.foundation.layout.Constrainable
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.constrainHeight
import org.jetbrains.compose.swing.foundation.layout.constrainWidth
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.opaque
import java.awt.Color
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.JScrollPane
import javax.swing.border.Border

@Composable
@ApiStatus.Internal
@OptIn(SwingComponentLibraryApi::class)
fun WrappingScrollPane(
  background: Color?,
  modifier: SwingModifier = SwingModifier,
  state: ScrollState = rememberScrollState(),
  viewportBorder: Border? = null,
  reserveVerticalScrollBar: Boolean = false,
  toolbarTop: Int? = null,
  content: @Composable @SwingComposable () -> Unit,
) {
  ScrollPane(
    factory = ::WrappingJBScrollPane,
    modifier = modifier.property(ScrollBarLayoutProperty, ScrollBarLayout(reserveVerticalScrollBar, toolbarTop)),
    style = {
      border(JBUI.Borders.empty())
      opaque(false)
    },
    state = state,
    horizontalScrollbar = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
    viewportBorder = viewportBorder,
  ) {
    Viewport(
      style = {
        background(background)
        opaque(background != null)
      },
      content = content,
    )
  }
}

private data class ScrollBarLayout(val reserveWidth: Boolean, val toolbarTop: Int?)

private val ScrollBarLayoutProperty = ComponentPropertyDescriptor<WrappingJBScrollPane, ScrollBarLayout>(
  name = "scrollBarLayout",
  read = { it.scrollBarLayout },
  write = { pane, value ->
    pane.scrollBarLayout = value
    pane.revalidate()
  },
)

private class WrappingJBScrollPane : JBScrollPane(), Constrainable {
  var scrollBarLayout = ScrollBarLayout(reserveWidth = false, toolbarTop = null)

  override fun isValidateRoot(): Boolean =
    super.isValidateRoot() && ComponentUtil.getParentOfType(ContentFittingPanel::class.java, this)?.contentFitter == null

  override fun doLayout() {
    super.doLayout()
    val top = scrollBarLayout.toolbarTop ?: return
    val bar = verticalScrollBar
    bar.setSize(bar.width, (top - bar.y - SCROLL_BAR_CORNER_GAP).coerceIn(0, bar.height))
  }

  override fun getViewportBorderBounds(): Rectangle {
    val bounds = super.getViewportBorderBounds()
    val bar = verticalScrollBar
    if (bar != null && bar.isVisible && !verticalScrollBarNeedsSpace()) {
      bounds.width += bar.width
      if (!componentOrientation.isLeftToRight) bounds.x -= bar.width
    }
    return bounds
  }

  override var constrainedWidth: Int = 0
    private set

  override var constrainedHeight: Int = 0
    private set

  override fun measure(constraints: Constraints) = with(constraints) {
    constrainedWidth = if (hasFixedWidth) minWidth else constrainWidth(maxIntrinsicWidth(maxHeight))
    constrainedHeight = if (hasFixedHeight) minHeight else constrainHeight(maxIntrinsicHeight(constrainedWidth))
  }

  private val content: Constrainable?
    get() = viewport?.view as? Constrainable

  private fun borderSize(): Dimension {
    val size = Dimension()
    JBInsets.addTo(size, insets)
    JBInsets.addTo(size, viewportBorder?.getBorderInsets(this))
    return size
  }

  private fun extraWidth(): Int =
    borderSize().width + if (scrollBarLayout.reserveWidth) verticalScrollBar.preferredSize.width else 0

  override fun minIntrinsicWidth(height: Int): Int {
    val view = content ?: return minimumSize.width
    return view.minIntrinsicWidth(Constraints.Infinity) + extraWidth()
  }

  override fun maxIntrinsicWidth(height: Int): Int {
    val view = content ?: return preferredSize.width
    return view.maxIntrinsicWidth(Constraints.Infinity) + extraWidth()
  }

  override fun minIntrinsicHeight(width: Int): Int = minimumSize.height

  override fun maxIntrinsicHeight(width: Int): Int {
    val view = content ?: return preferredSize.height
    val borders = borderSize()
    val viewWidth = if (width == Constraints.Infinity) view.maxIntrinsicWidth(Constraints.Infinity)
                    else (width - borders.width).coerceAtLeast(0)
    return view.maxIntrinsicHeight(viewWidth) + borders.height
  }
}

private const val SCROLL_BAR_CORNER_GAP: Int = 3
