// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.components

import org.jetbrains.annotations.ApiStatus
import java.awt.Component
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.Shape
import java.awt.event.KeyEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JScrollBar
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent
import javax.swing.text.AbstractDocument
import javax.swing.text.AttributeSet
import javax.swing.text.BoxView
import javax.swing.text.ComponentView
import javax.swing.text.Element
import javax.swing.text.StyleConstants
import javax.swing.text.View
import javax.swing.text.ViewFactory
import javax.swing.text.html.HTML
import kotlin.math.ceil

/**
 * Keeps each table in the document and adds horizontal scrolling when its columns exceed the available width. A table
 * with `dir="rtl"` sits at the right side, see [isMirroredTable]. Shift with the mouse wheel scrolls the table under the
 * pointer, see [scrollHtmlTableAt].
 */
@ApiStatus.Experimental
class ScrollableTablesExtension : JBHtmlPaneMouseWheelExtension {
  override fun invoke(element: Element, view: View): View? =
    if (element.attributes.getAttribute(StyleConstants.NameAttribute) == HTML.Tag.TABLE) HtmlTableView(element, view) else null

  override fun handleMouseWheel(pane: JEditorPane, event: MouseWheelEvent): Boolean = pane.scrollHtmlTableAt(event)
}

/**
 * Scrolls the table under the pointer of [event] when the event scrolls horizontally. Shift with the mouse wheel and a
 * horizontal touchpad gesture both give such an event. Returns `true` when the table consumed the event.
 *
 * The scrollbar of a table is no child of a scroll pane, so no scroll pane takes these events for it.
 */
private fun JEditorPane.scrollHtmlTableAt(event: MouseWheelEvent): Boolean {
  if (!event.isShiftDown || event.isConsumed) return false
  val document = document as? AbstractDocument
  document?.readLock()
  val table = try {
    htmlTableAt(event.point)
  }
  finally {
    document?.readUnlock()
  }
  return table?.scroll(event) == true
}

private fun JEditorPane.htmlTableAt(point: Point): HtmlTableView? {
  val insets = insets
  var view = ui.getRootView(this)
  var allocation: Shape = Rectangle(insets.left, insets.top, width - insets.left - insets.right, height - insets.top - insets.bottom)
  while (view !is HtmlTableView) {
    val (index, child) = (0 until view.viewCount).firstNotNullOfOrNull { index ->
      view.getChildAllocation(index, allocation)?.takeIf { it.contains(point) }?.let { index to it }
    } ?: return null
    allocation = child
    view = view.getView(index)
  }
  return view
}

@ApiStatus.Internal
class HtmlTableView(element: Element, private val table: View) : BoxView(element, Y_AXIS) {
  private val scrollBar = HtmlTableScrollBar().apply {
    isVisible = false
    isFocusable = true
    for (key in listOf(KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN, KeyEvent.VK_HOME, KeyEvent.VK_END)) {
      registerKeyboardAction({
        value = when (key) {
          KeyEvent.VK_LEFT -> value - unitIncrement
          KeyEvent.VK_RIGHT -> value + unitIncrement
          KeyEvent.VK_PAGE_UP -> value - blockIncrement
          KeyEvent.VK_PAGE_DOWN -> value + blockIncrement
          KeyEvent.VK_HOME -> minimum
          else -> maximum
        }
      }, KeyStroke.getKeyStroke(key, 0), JComponent.WHEN_FOCUSED)
    }
    addAdjustmentListener {
      layoutChanged(X_AXIS)
      container?.repaint()
    }
  }
  private val scrollBarView = HtmlTableScrollBarView(element, scrollBar)

  /** See [scrollHtmlTableAt]. */
  fun scroll(event: MouseWheelEvent): Boolean {
    if (!scrollBar.isVisible) return false
    if (scrollBar.handleMouseWheelEvent(event)) return event.isConsumed
    // The scrollbar declines the event in the power save mode and in a remote session. The plain wheel scroll then applies.
    scrollBar.value += when (event.scrollType) {
      MouseWheelEvent.WHEEL_UNIT_SCROLL -> event.unitsToScroll * scrollBar.unitIncrement
      MouseWheelEvent.WHEEL_BLOCK_SCROLL -> event.wheelRotation * scrollBar.blockIncrement
      else -> return false
    }
    event.consume()
    return true
  }

  override fun loadChildren(factory: ViewFactory?) {
    replace(0, viewCount, arrayOf(table, scrollBarView))
  }

  // A table resolves its inherited CSS, such as the body text color and font, through the attributes of its parent
  // view. This wrapper is not an HTML view, so it passes on the attributes of its own parent. The bare table element
  // has no body rules, and its text would paint black.
  override fun getAttributes(): AttributeSet = parent?.attributes ?: super.getAttributes()

  override fun getMinimumSpan(axis: Int): Float = if (axis == X_AXIS) 0f else super.getMinimumSpan(axis)

  override fun getPreferredSpan(axis: Int): Float = if (axis == X_AXIS) table.getPreferredSpan(axis) else super.getPreferredSpan(axis)

  override fun getMaximumSpan(axis: Int): Float = if (axis == X_AXIS) table.getMaximumSpan(axis) else super.getMaximumSpan(axis)

  override fun getAlignment(axis: Int): Float = when {
    axis != X_AXIS -> super.getAlignment(axis)
    isMirrored() -> 1f
    else -> table.getAlignment(axis)
  }

  override fun setSize(width: Float, height: Float) {
    val extent = width.toInt().coerceAtLeast(0)
    val contentWidth = ceil(table.getMinimumSpan(X_AXIS)).toInt().coerceAtLeast(extent)
    val scrolling = contentWidth > extent
    var value = scrollBar.value
    if (scrollBar.isVisible != scrolling) {
      scrollBar.isVisible = scrolling
      // A mirrored table starts at its right side, where its first column is.
      if (scrolling && isMirrored()) value = contentWidth - extent
      preferenceChanged(scrollBarView, false, true)
    }
    scrollBar.setValues(value.coerceAtMost(contentWidth - extent), extent, 0, contentWidth)
    scrollBar.unitIncrement = container?.font?.size ?: 1
    scrollBar.blockIncrement = extent
    super.setSize(width, height)
  }

  /**
   * A table that is wider than [targetSpan] scrolls. A mirrored table, see [isMirroredTable], puts its right side at the
   * right side of the pane. When it scrolls, it starts at its right side, see [setSize].
   */
  override fun layoutMinorAxis(targetSpan: Int, axis: Int, offsets: IntArray, spans: IntArray) {
    if (isMirrored() && scrollBar.maximum <= targetSpan) {
      val width = ceil(table.getPreferredSpan(X_AXIS)).toInt().coerceIn(0, targetSpan)
      offsets[0] = targetSpan - width
      spans[0] = width
    }
    else {
      offsets[0] = -scrollBar.value
      spans[0] = scrollBar.maximum
    }
    offsets[1] = 0
    spans[1] = targetSpan
  }

  private fun isMirrored(): Boolean = element.isMirroredTable()

  override fun paint(g: Graphics, allocation: Shape) {
    val clipped = g.create()
    try {
      val bounds = allocation.bounds
      if (!isAllocationValid) setSize(bounds.width.toFloat(), bounds.height.toFloat())
      clipped.clipRect(bounds.x, bounds.y, bounds.width, bounds.height)
      super.paint(clipped, allocation)
    }
    finally {
      clipped.dispose()
    }
  }

  override fun getViewIndexAtPosition(pos: Int): Int = 0

  // The table owns document changes. The scrollbar is not an HTML child.
  override fun insertUpdate(event: DocumentEvent, allocation: Shape?, factory: ViewFactory?) {
    table.insertUpdate(event, tableAllocation(allocation), factory)
  }

  override fun removeUpdate(event: DocumentEvent, allocation: Shape?, factory: ViewFactory?) {
    table.removeUpdate(event, tableAllocation(allocation), factory)
  }

  override fun changedUpdate(event: DocumentEvent, allocation: Shape?, factory: ViewFactory?) {
    table.changedUpdate(event, tableAllocation(allocation), factory)
  }

  private fun tableAllocation(allocation: Shape?): Shape? = allocation?.let { getChildAllocation(0, it) }

  companion object {
    /** The height of the horizontal scrollbar under a table that is wider than its pane, see [ScrollableTablesExtension]. */
    fun scrollBarHeight(): Int = HtmlTableScrollBar().preferredSize.height
  }
}

/** An opaque scrollbar keeps its track and thumb visible when macOS uses overlay scrollbars. */
private class HtmlTableScrollBar : JBScrollBar(HORIZONTAL) {
  override fun setOpaque(isOpaque: Boolean) {
    super.setOpaque(true)
  }
}

private class HtmlTableScrollBarView(element: Element, private val scrollBar: JScrollBar) : ComponentView(element) {
  override fun createComponent(): Component = scrollBar

  override fun getMinimumSpan(axis: Int): Float = getPreferredSpan(axis)

  override fun getPreferredSpan(axis: Int): Float =
    if (axis == Y_AXIS && scrollBar.isVisible) scrollBar.preferredSize.height.toFloat() else 0f

  override fun getMaximumSpan(axis: Int): Float = if (axis == X_AXIS) Int.MAX_VALUE.toFloat() else getPreferredSpan(axis)
}

/**
 * Whether [this] table shows its columns from right to left. Swing has no right-to-left table layout, so the HTML of
 * such a table gives it `dir="rtl"` and the cells of each row in the reverse order.
 */
private fun Element.isMirroredTable(): Boolean =
  (attributes.getAttribute(HTML.Attribute.DIR) as? String).equals("rtl", ignoreCase = true)
