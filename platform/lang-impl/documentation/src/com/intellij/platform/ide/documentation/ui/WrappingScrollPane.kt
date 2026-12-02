// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Composable
import com.intellij.ui.components.JBScrollPane
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.annotations.HorizontalScrollbarPolicy
import org.jetbrains.compose.swing.annotations.InternalSwingUiApi
import org.jetbrains.compose.swing.annotations.SwingComposable
import org.jetbrains.compose.swing.annotations.VerticalScrollbarPolicy
import org.jetbrains.compose.swing.components.layout.ScrollState
import org.jetbrains.compose.swing.components.layout.rememberScrollState
import org.jetbrains.compose.swing.foundation.layout.Constrainable
import org.jetbrains.compose.swing.foundation.layout.ConstrainedPanel
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.constrainHeight
import org.jetbrains.compose.swing.foundation.layout.constrainWidth
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.ContainerStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.JScrollPane
import javax.swing.JViewport
import javax.swing.border.Border
import org.jetbrains.compose.swing.components.layout.ScrollPane as ComposeSwingScrollPane

@Composable
@ApiStatus.Internal
@OptIn(InternalSwingUiApi::class)
fun WrappingScrollPane(
  modifier: SwingModifier = SwingModifier,
  style: SwingStyle<ContainerStyleScope> = SwingStyle,
  viewportStyle: SwingStyle<ContainerStyleScope> = SwingStyle,
  state: ScrollState = rememberScrollState(),
  @HorizontalScrollbarPolicy horizontalScrollbar: Int = JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED,
  viewportBorder: Border? = null,
  reserveVerticalScrollBar: Boolean = false,
  propagateSizeChanges: Boolean = false,
  scrollBarsEndBefore: Rectangle? = null,
  content: @Composable @SwingComposable () -> Unit,
) {
  ComposeSwingScrollPane(
    factory = { WrappingJBScrollPane(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, horizontalScrollbar) },
    modifier = modifier
      .property(ReserveVerticalScrollBarProperty, reserveVerticalScrollBar)
      .property(PropagateSizeChangesProperty, propagateSizeChanges)
      .property(ScrollBarsEndBeforeProperty, scrollBarsEndBefore?.let(::Rectangle)),
    style = style,
    state = state,
    horizontalScrollbar = horizontalScrollbar,
    viewportBorder = viewportBorder,
  ) {
    Viewport(style = viewportStyle) {
      SwingNode(factory = { ViewportWidthView() }, content = content)
    }
  }
}

private class ViewportWidthView : ConstrainedPanel() {
  override fun getPreferredSize(): Dimension {
    val viewport = parent as? JViewport
    if (isPreferredSizeSet || viewport == null || viewport.width <= 0) return super.getPreferredSize()
    return Dimension(viewport.width, maxIntrinsicHeight(viewport.width))
  }

  override fun getScrollableTracksViewportWidth(): Boolean = true
}

private val ReserveVerticalScrollBarProperty = ComponentPropertyDescriptor<WrappingJBScrollPane, Boolean>(
  name = "reserveVerticalScrollBar",
  read = { it.reserveVerticalScrollBar },
  write = { pane, value -> pane.reserveVerticalScrollBar = value },
)

private val PropagateSizeChangesProperty = ComponentPropertyDescriptor<WrappingJBScrollPane, Boolean>(
  name = "propagateSizeChanges",
  read = { it.propagateSizeChanges },
  write = { pane, value -> pane.propagateSizeChanges = value },
)

private val ScrollBarsEndBeforeProperty = ComponentPropertyDescriptor<WrappingJBScrollPane, Rectangle?>(
  name = "scrollBarsEndBefore",
  read = { it.scrollBarsEndBefore },
  write = { pane, value -> pane.scrollBarsEndBefore = value },
)

private class WrappingJBScrollPane(
  @VerticalScrollbarPolicy vsbPolicy: Int,
  @HorizontalScrollbarPolicy hsbPolicy: Int,
) : JBScrollPane(vsbPolicy, hsbPolicy), Constrainable {
  override var constrainedWidth: Int = 0
    private set

  override var constrainedHeight: Int = 0
    private set

  var reserveVerticalScrollBar: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      revalidate()
    }

  var propagateSizeChanges: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      revalidate()
    }

  var scrollBarsEndBefore: Rectangle? = null
    set(value) {
      if (field == value) return
      field = value
      revalidate()
    }

  private val constrainableContent: Constrainable?
    get() = viewport?.view as? Constrainable

  override fun isValidateRoot(): Boolean = !propagateSizeChanges && super.isValidateRoot()

  override fun doLayout() {
    super.doLayout()
    scrollBarsEndBefore?.let(::endScrollBarsBefore)
  }

  override fun getPreferredSize(): Dimension {
    if (isPreferredSizeSet || constrainableContent == null) return super.getPreferredSize()
    val width = maxIntrinsicWidth(Constraints.Infinity)
    return Dimension(width, maxIntrinsicHeight(width))
  }

  override fun measure(constraints: Constraints) {
    val width = if (constraints.hasFixedWidth) constraints.minWidth else constraints.constrainWidth(maxIntrinsicWidth(constraints.maxHeight))
    val height = if (constraints.hasFixedHeight) constraints.minHeight else constraints.constrainHeight(maxIntrinsicHeight(width))
    constrainedWidth = width
    constrainedHeight = height
  }

  override fun minIntrinsicWidth(height: Int): Int {
    val content = constrainableContent
    if (isMinimumSizeSet || content == null) return super.getMinimumSize().width
    return content.minIntrinsicWidth(Constraints.Infinity) + preferredHorizontalChrome()
  }

  override fun maxIntrinsicWidth(height: Int): Int {
    val content = constrainableContent
    if (isPreferredSizeSet || content == null) return super.getPreferredSize().width
    return content.maxIntrinsicWidth(Constraints.Infinity) + preferredHorizontalChrome()
  }

  override fun minIntrinsicHeight(width: Int): Int = super.getMinimumSize().height

  override fun maxIntrinsicHeight(width: Int): Int {
    val content = constrainableContent
    if (isPreferredSizeSet || content == null) return super.getPreferredSize().height
    val contentHeight = if (width == Constraints.Infinity) {
      content.maxIntrinsicHeight(content.maxIntrinsicWidth(Constraints.Infinity))
    }
    else {
      content.maxIntrinsicHeight((width - viewportHorizontalChrome()).coerceAtLeast(0))
    }
    return contentHeight + verticalChromeHeight()
  }

  private fun baseHorizontalChrome(): Int {
    val insets = insets
    val viewportInsets = viewportBorder?.getBorderInsets(this)
    val rowHeaderWidth = rowHeader?.takeIf { it.isVisible }?.preferredSize?.width ?: 0
    return insets.left + insets.right + (viewportInsets?.let { it.left + it.right } ?: 0) + rowHeaderWidth
  }

  private fun alwaysOpaqueVerticalScrollBarWidth(): Int {
    val bar = verticalScrollBar ?: return 0
    return if (verticalScrollBarPolicy == VERTICAL_SCROLLBAR_ALWAYS && bar.isEnabled && bar.isOpaque) bar.preferredSize.width else 0
  }

  private fun reservedVerticalScrollBarWidth(): Int = if (reserveVerticalScrollBar) verticalScrollBar.preferredSize.width else 0

  private fun viewportHorizontalChrome(): Int = baseHorizontalChrome() + alwaysOpaqueVerticalScrollBarWidth()

  private fun preferredHorizontalChrome(): Int =
    baseHorizontalChrome() + maxOf(alwaysOpaqueVerticalScrollBarWidth(), reservedVerticalScrollBarWidth())

  private fun verticalChromeHeight(): Int {
    val insets = insets
    val viewportInsets = viewportBorder?.getBorderInsets(this)
    val columnHeaderHeight = columnHeader?.takeIf { it.isVisible }?.preferredSize?.height ?: 0
    val bar = horizontalScrollBar
    val alwaysOpaqueBarHeight =
      if (bar != null && horizontalScrollBarPolicy == HORIZONTAL_SCROLLBAR_ALWAYS && bar.isEnabled && bar.isOpaque) bar.preferredSize.height else 0
    return insets.top + insets.bottom + (viewportInsets?.let { it.top + it.bottom } ?: 0) + columnHeaderHeight + alwaysOpaqueBarHeight
  }

  private fun endScrollBarsBefore(corner: Rectangle) {
    verticalScrollBar?.let { it.setSize(it.width, (corner.y - SCROLL_BAR_CORNER_GAP).coerceAtLeast(0)) }
    horizontalScrollBar?.let { it.setSize((corner.x - SCROLL_BAR_CORNER_GAP).coerceAtLeast(0), it.height) }
  }
}

private const val SCROLL_BAR_CORNER_GAP: Int = 3
