// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.Cell
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.components.BorderLayoutPanel
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import javax.swing.JComponent
import javax.swing.JViewport
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent
import javax.swing.text.JTextComponent

/** The smallest width of a field of the detail editor, in unscaled pixels. */
private const val MIN_FIELD_WIDTH = 120

/** The smallest width of the holder while it shows the placeholder, in unscaled pixels. */
private const val MIN_EMPTY_WIDTH = 200

/** The step of a scroll by one unit, in unscaled pixels. */
private const val SCROLL_UNIT_INCREMENT = 10

/**
 * The holder of the detail editor in a scroll pane.
 *
 * The holder follows the width of the viewport while the viewport is at least as wide as [getMinimumSize].
 * The fields shrink with the viewport. A narrower viewport gets a horizontal scroll bar.
 * While the holder shows the placeholder, it follows the height of the viewport and has a minimum width.
 */
internal class DetailHolder : BorderLayoutPanel(), Scrollable {
  private var placeholder: JBPanelWithEmptyText? = null

  /** The text of the placeholder, or null while the holder shows a detail editor. */
  val emptyText: StatusText? get() = placeholder?.emptyText

  init {
    showPlaceholder { }
  }

  /** Shows [component] in place of the previous content. */
  fun showDetail(component: JComponent) {
    placeholder = null
    removeAll()
    addToCenter(component)
    revalidate()
    repaint()
  }

  /** Shows a new placeholder in place of the previous content. [fill] sets the text of the placeholder. */
  fun showPlaceholder(fill: (StatusText) -> Unit) {
    val shown = JBPanelWithEmptyText()
    shown.emptyText.clear()
    fill(shown.emptyText)
    placeholder = shown
    removeAll()
    addToCenter(shown)
    revalidate()
    repaint()
  }

  private fun tracksViewportWidth(): Boolean {
    val viewport = parent as? JViewport ?: return true
    return viewport.width >= minimumSize.width
  }

  override fun getMinimumSize(): Dimension {
    val result = super.getMinimumSize()
    return if (placeholder != null) Dimension(maxOf(result.width, JBUI.scale(MIN_EMPTY_WIDTH)), result.height) else result
  }

  override fun getPreferredSize(): Dimension {
    val result = super.getPreferredSize()
    return if (tracksViewportWidth()) result else Dimension(minimumSize.width, result.height)
  }

  override fun getPreferredScrollableViewportSize(): Dimension = super.getPreferredSize()

  override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
    JBUI.scale(SCROLL_UNIT_INCREMENT)

  override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
    if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width

  override fun getScrollableTracksViewportWidth(): Boolean = tracksViewportWidth()

  override fun getScrollableTracksViewportHeight(): Boolean = placeholder != null
}

/**
 * The scroll pane of [holder].
 * Its minimum width is the minimum width of the holder, the insets, and the width of the vertical scroll bar.
 * The scroll pane is not a validate root.
 */
internal class DetailScrollPane(private val holder: DetailHolder) : JBScrollPane(holder) {
  init {
    border = JBUI.Borders.empty()
    viewportBorder = JBUI.Borders.empty()
  }

  override fun isValidateRoot(): Boolean = false

  override fun getMinimumSize(): Dimension {
    val result = super.getMinimumSize()
    val insets = border?.getBorderInsets(this) ?: JBUI.emptyInsets()
    val bar = if (reservesBarWidth()) verticalScrollBar.preferredSize.width else 0
    result.width = maxOf(result.width, holder.minimumSize.width + insets.left + insets.right + bar)
    return result
  }

  private fun reservesBarWidth(): Boolean =
    verticalScrollBarPolicy != ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER && !isOverlappingScrollBar
}

/** Returns the splitter of the page: [list] on the left and [detail] on the right. Each side keeps its minimum width. */
internal fun createPageSplitter(list: JComponent, detail: JComponent): OnePixelSplitter =
  OnePixelSplitter(false, "ContainerEngines.splitter.proportion", 0.3f).apply {
    firstComponent = list
    secondComponent = detail
  }

/**
 * Lets the field shrink below its preferred width, down to [MIN_FIELD_WIDTH].
 * The field does not grow above its preferred width.
 */
internal fun <T : JComponent> Cell<T>.shrinkable(): Cell<T> = resizableColumn().applyToComponent {
  (this as? ComboBox<*>)?.isUsePreferredSizeAsMinimum = false
  minimumSize = Dimension(JBUI.scale(MIN_FIELD_WIDTH), preferredSize.height)
}

/**
 * Shows the start of the text while the field has no focus.
 * Shows the whole text as a tooltip while the field is too narrow for it.
 */
internal fun JTextComponent.showCutText() {
  fun updateToolTip() {
    val insets = border?.getBorderInsets(this) ?: JBUI.emptyInsets()
    val available = width - insets.left - insets.right
    toolTipText = text.takeIf { it.isNotEmpty() && getFontMetrics(font).stringWidth(it) > available }
  }

  fun showStart() {
    if (!hasFocus()) caretPosition = 0
  }
  document.addDocumentListener(object : DocumentAdapter() {
    override fun textChanged(e: DocumentEvent) {
      updateToolTip()
      ApplicationManager.getApplication().invokeLater({ showStart() }, ModalityState.stateForComponent(this@showCutText))
    }
  })
  addComponentListener(object : ComponentAdapter() {
    override fun componentResized(e: ComponentEvent) = updateToolTip()
  })
  addFocusListener(object : FocusAdapter() {
    override fun focusLost(e: FocusEvent) {
      if (!e.isTemporary) showStart()
    }
  })
}
