// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.toolWindow

import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.WindowInfo
import com.intellij.openapi.wm.impl.AbstractDroppableStripe
import com.intellij.openapi.wm.impl.SquareStripeButton
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.toolWindow.extendedToolWindowsUi.ToolWindowStripeExtension
import com.intellij.ui.JBColor
import com.intellij.ui.awt.DevicePoint
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

internal open class ToolWindowPaneNewButtonManager(paneId: String, isPrimary: Boolean) : ToolWindowButtonManager {

  constructor(paneId: String) : this(paneId, true)

  internal val left = ToolWindowLeftToolbar(paneId, isPrimary)
  internal val right = ToolWindowRightToolbar(paneId, isPrimary)

  internal val top: ToolWindowToolbar?
  internal val bottom: ToolWindowToolbar?

  private var showButtons = true
  private var isStripesOverlaid = false

  private val visibleToolbarsListeners = mutableListOf<(Boolean, Boolean) -> Unit>()
  private var lastNotifiedVisibleToolbars: Pair<Boolean, Boolean>? = null

  override val isNewUi: Boolean
    get() = true

  init {
    if (ToolWindowStripeExtension.exists) {
      top = ToolWindowStripeExtension.createTopToolWindowToolbar(paneId, isPrimary)
      bottom = ToolWindowStripeExtension.createBottomToolWindowToolbar(paneId, isPrimary)
    }
    else {
      top = null
      bottom = null
    }

    allToolbars().forEach {
      it.addVisibleButtonsListener { updateToolStripesVisibility() }
    }
  }

  override fun setupToolWindowPane(pane: JComponent) {
    left.topStripe.bottomAnchorDropAreaComponent = pane
    left.bottomStripe.bottomAnchorDropAreaComponent = pane
    left.footerStripe.bottomAnchorDropAreaComponent = pane
    right.topStripe.bottomAnchorDropAreaComponent = pane
    right.bottomStripe.bottomAnchorDropAreaComponent = pane
    top?.topStripe?.bottomAnchorDropAreaComponent = pane
    bottom?.topStripe?.bottomAnchorDropAreaComponent = pane
  }

  override fun wrapWithControls(pane: ToolWindowPane): JComponent {
    return JPanel(BorderLayout()).apply {
      background = JBColor.namedColor("MainWindow.background", JBColor.PanelBackground)
      add(pane, BorderLayout.CENTER)
      add(left, BorderLayout.WEST)
      add(right, BorderLayout.EAST)
      top?.let { add(it, BorderLayout.NORTH) }
      bottom?.let { add(it, BorderLayout.SOUTH) }
      InternalUICustomization.getInstance()?.configureToolWindowPane(this, this@ToolWindowPaneNewButtonManager)
    }
  }

  override fun updateToolStripesVisibility(showButtons: Boolean, state: ToolWindowPaneState): Boolean {
    this.showButtons = showButtons
    this.isStripesOverlaid = state.isStripesOverlaid
    return updateToolStripesVisibility()
  }

  internal fun updateToolStripesVisibility(): Boolean {
    val visible = this.showButtons || this.isStripesOverlaid
    val isLeftVisible = visible && left.hasVisibleButtons()
    val isRightVisible = visible && right.hasVisibleButtons()
    var result = left.isVisible != isLeftVisible || right.isVisible != isRightVisible
    left.isVisible = isLeftVisible
    right.isVisible = isRightVisible
    left.updateNamedState()
    right.updateNamedState()

    top?.let {
      val newVisible = visible && it.hasVisibleButtons()
      result = result || it.isVisible != newVisible
      it.isVisible = newVisible
    }
    bottom?.let {
      val newVisible = visible && it.hasVisibleButtons()
      result = result || it.isVisible != newVisible
      it.isVisible = newVisible
    }

    val visibleToolbars = isLeftVisible to isRightVisible
    if (lastNotifiedVisibleToolbars != visibleToolbars) {
      lastNotifiedVisibleToolbars = visibleToolbars
      visibleToolbarsListeners.forEach { it(isLeftVisible, isRightVisible) }
    }
    return result
  }
  internal fun addVisibleToolbarsListener(listener: (Boolean, Boolean) -> Unit) {
    visibleToolbarsListeners.add(listener)
  }

  override fun initMoreButton(project: Project) {
    left.initMoreButton(project)
    right.initMoreButton(project)
  }

  override fun updateResizeState(toolbar: ToolWindowToolbar?) {
    left.updateResizeState(toolbar)
    right.updateResizeState(toolbar)
  }

  override fun layout(size: Dimension, layeredPane: JComponent) {
    layeredPane.setBounds(0, 0, size.width, size.height)
  }

  override fun validateAndRepaint() {
  }

  override fun revalidateNotEmptyStripes() {
  }

  override fun getBottomHeight(): Int = 0

  override fun getStripeFor(anchor: ToolWindowAnchor, isSplit: Boolean?): AbstractDroppableStripe {
    val horizontalToolbar = getHorizontalToolbar(anchor)
    if (horizontalToolbar != null) {
      return horizontalToolbar.getStripeFor(anchor)
    }

    return when (anchor) {
      ToolWindowAnchor.LEFT -> left.getStripeFor(anchor)
      ToolWindowAnchor.BOTTOM -> isSplit?.let { if (it) right.getStripeFor(anchor) else left.getStripeFor(anchor) }
                                 ?: throw IllegalArgumentException("Split mode isn't expected to be used here, anchor: " + anchor.displayName)
      ToolWindowAnchor.RIGHT -> right.getStripeFor(anchor)
      else -> throw IllegalArgumentException("Anchor=$anchor")
    }
  }

  override fun getStripeFor(devicePoint: DevicePoint, preferred: AbstractDroppableStripe, pane: JComponent): AbstractDroppableStripe? {
    val screenPoint = devicePoint.getLocationOnScreen(pane)
    return if (preferred.containsPoint(screenPoint)) {
      preferred
    }
    else {
      bottom?.getStripeFor(screenPoint)
      ?: top?.getStripeFor(screenPoint)
      ?: left.getStripeFor(screenPoint)
      ?: right.getStripeFor(screenPoint)
    }
  }

  override fun getStripeWidth(anchor: ToolWindowAnchor): Int {
    if (anchor == ToolWindowAnchor.BOTTOM || anchor == ToolWindowAnchor.TOP) return 0
    val stripe = getStripeFor(anchor, null)
    return if (stripe.isVisible && stripe.isShowing) stripe.width else 0
  }

  override fun getStripeHeight(anchor: ToolWindowAnchor): Int {
    val horizontalToolbar = getHorizontalToolbar(anchor)
    if (horizontalToolbar != null && horizontalToolbar.isVisible && horizontalToolbar.isShowing) {
      return horizontalToolbar.height
    }
    // New UI without ToolWindowStripeExtension only shows stripes on the LEFT + RIGHT. There is no TOP, and while BOTTOM is used, it is shown on the left, so has no height
    return 0
  }

  fun getSquareStripeFor(anchor: ToolWindowAnchor): ToolWindowToolbar {
    val horizontalToolbar = getHorizontalToolbar(anchor)
    if (horizontalToolbar != null) {
      return horizontalToolbar
    }
    return when (anchor) {
      ToolWindowAnchor.TOP, ToolWindowAnchor.RIGHT -> right
      ToolWindowAnchor.BOTTOM, ToolWindowAnchor.LEFT -> left
      else -> throw java.lang.IllegalArgumentException("Anchor=$anchor")
    }
  }

  fun getMoreButton(anchor: ToolWindowAnchor): MoreSquareStripeButton {
    return when (anchor) {
      ToolWindowAnchor.LEFT -> left.moreButton
      ToolWindowAnchor.RIGHT -> right.moreButton
      else -> throw java.lang.IllegalArgumentException("Anchor=$anchor")
    }
  }

  fun updateMoreButtons() {
    left.moreButton.update()
    right.moreButton.update()
  }

  override fun startDrag() {
    allToolbars().forEach {
      if (it.isVisible) {
        it.startDrag()
      }
    }
  }

  override fun stopDrag() {
    allToolbars().forEach {
      if (it.isVisible) {
        it.stopDrag()
      }
    }
  }

  override fun reset() {
    allToolbars().forEach {
      it.reset()
    }
  }

  fun refreshUi() {
    allToolbars().forEach {
      it.repaint()
    }
  }

  private fun findToolbar(anchor: ToolWindowAnchor, isSplit: Boolean): ToolWindowToolbar {
    val horizontalToolbar = getHorizontalToolbar(anchor)
    if (horizontalToolbar != null) {
      return horizontalToolbar
    }

    return when (anchor) {
      ToolWindowAnchor.LEFT -> left
      ToolWindowAnchor.BOTTOM -> if (isSplit) right else left
      ToolWindowAnchor.RIGHT -> right
      else -> left
    }
  }

  private fun getHorizontalToolbar(anchor: ToolWindowAnchor): ToolWindowToolbar? {
    if (ToolWindowStripeExtension.exists) {
      return when (anchor) {
        ToolWindowAnchor.TOP -> top
        ToolWindowAnchor.BOTTOM -> bottom
        else -> null
      }
    }
    return null
  }

  private fun allToolbars(): List<ToolWindowToolbar> {
    return listOfNotNull(left, right, top, bottom)
  }

  override fun createStripeButton(
    toolWindow: ToolWindowImpl,
    info: WindowInfo,
    task: RegisterToolWindowTask?,
    isRefreshedAfterRegistration: Boolean,
  ): StripeButtonManager {
    val manager = createStripeButton(toolWindow, isRefreshedAfterRegistration)

    findStripe(toolWindow = toolWindow, anchor = toolWindow.windowInfo.anchor, isSplit = toolWindow.isSplitMode).addButton(manager)
    return manager
  }

  /** A [ToolWindowImpl.isInLeftToolbarFooter] window has its button in the footer of the left toolbar while it stays on the left. */
  private fun findStripe(toolWindow: ToolWindowImpl, anchor: ToolWindowAnchor, isSplit: Boolean): AbstractDroppableStripe {
    if (toolWindow.isInLeftToolbarFooter && anchor == ToolWindowAnchor.LEFT) {
      return left.footerStripe
    }
    return findToolbar(anchor, isSplit).getStripeFor(anchor)
  }

  protected fun createStripeButton(toolWindow: ToolWindowImpl, isRefreshedAfterRegistration: Boolean = false): StripeButtonManager {
    val squareStripeButton = SquareStripeButton(toolWindow, syncsOnFirstUpdate = isRefreshedAfterRegistration)
    return object : StripeButtonManager {
      override val id: String = toolWindow.id
      override val toolWindow: ToolWindowImpl = toolWindow

      override val windowDescriptor: WindowInfo
        get() = toolWindow.windowInfo

      override fun updateState(toolWindow: ToolWindowImpl) {
        Toggleable.setSelected(squareStripeButton.presentation, toolWindow.isVisible)
        squareStripeButton.updateIcon()
      }

      override fun updatePresentation() {
        squareStripeButton.updatePresentation()
      }

      override fun updateIcon(icon: Icon?) {
        squareStripeButton.updatePresentation()
      }

      override fun remove(anchor: ToolWindowAnchor, split: Boolean) {
        findStripe(toolWindow = toolWindow, anchor = anchor, isSplit = split).removeButton(this)
      }

      override fun getComponent() = squareStripeButton

      override fun toString() = "SquareStripeButtonManager(windowInfo=${toolWindow.windowInfo})"
    }
  }

  override fun hasButtons(): Boolean =
    allToolbars().any { it.hasButtons() }
}
