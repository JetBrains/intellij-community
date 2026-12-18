// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.toolWindow

import com.intellij.accessibility.AccessibilityUtils
import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.ui.VerticalFlowLayout
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.impl.AbstractDroppableStripe
import com.intellij.openapi.wm.impl.AbstractSquareStripeButton
import com.intellij.openapi.wm.impl.LayoutData
import com.intellij.openapi.wm.impl.SquareStripeButton
import com.intellij.openapi.wm.impl.installItemsFocusTraversal
import com.intellij.openapi.wm.impl.restoreFocusFromPart
import com.intellij.toolWindow.extendedToolWindowsUi.ToolWindowStripeExtension
import com.intellij.ui.ComponentUtil
import com.intellij.ui.UIBundle
import com.intellij.ui.components.JBPanel
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.LayoutManager
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.JComponent
import javax.swing.border.Border
import kotlin.math.max

@ApiStatus.Internal
abstract class ToolWindowToolbar(private val isPrimary: Boolean, val anchor: ToolWindowAnchor) : JBPanel<ToolWindowToolbar>() {
  lateinit var defaults: List<String>

  /**
   * With the ToolWindowStripeExtension the bottomStripe is unused
   */
  internal abstract val bottomStripe: StripeV2
  internal abstract val topStripe: StripeV2

  /**
   * The buttons below every other button of the toolbar. Only the left toolbar has it.
   * It holds the windows with [com.intellij.openapi.wm.impl.ToolWindowImpl.isInLeftToolbarFooter], and it accepts no drop.
   */
  internal open val footerStripe: StripeV2? get() = null

  internal abstract val moreButton: MoreSquareStripeButton

  private val myResizeManager = ResizeStripeManager(this)

  private var hasVisibleButtons = false
  private val visibleButtonsListeners = mutableListOf<() -> Unit>()

  init {
    // not in `init()`, which a subclass replaces: a focusable button outside a focus cycle root joins the Tab order of the frame
    installItemsFocusTraversal(this, ::getFocusableButtons)
    DumbAwareAction.create { restoreFocusFromPart(this) }
      .registerCustomShortcutSet(KeyEvent.VK_ESCAPE, 0, this)
  }

  protected open fun init() {
    layout = myResizeManager.createLayout()
    isOpaque = true
    background = JBUI.CurrentTheme.ToolWindow.stripeBackground()

    val topWrapper = JBPanel<JBPanel<*>>(BorderLayout()).apply {
      border = JBUI.Borders.customLineTop(JBUI.CurrentTheme.MainToolbar.borderColor())
    }
    border = createBorder()
    topStripe.background = JBUI.CurrentTheme.ToolWindow.stripeBackground()
    bottomStripe.background = JBUI.CurrentTheme.ToolWindow.stripeBackground()
    topWrapper.background = JBUI.CurrentTheme.ToolWindow.stripeBackground()
    val footer = footerStripe
    footer?.background = JBUI.CurrentTheme.ToolWindow.stripeBackground()

    if (ToolWindowStripeExtension.exists) {
      topWrapper.add(topStripe, BorderLayout.CENTER)
      add(topWrapper, BorderLayout.CENTER)
      footer?.let { add(it, BorderLayout.SOUTH) }
    }
    else {
      topWrapper.add(topStripe, BorderLayout.NORTH)
      add(topWrapper, BorderLayout.NORTH)
      if (footer == null) {
        add(bottomStripe, BorderLayout.SOUTH)
      }
      else {
        val bottomWrapper = JBPanel<JBPanel<*>>(BorderLayout()).apply {
          isOpaque = false
          add(bottomStripe, BorderLayout.CENTER)
          add(footer, BorderLayout.SOUTH)
        }
        add(bottomWrapper, BorderLayout.SOUTH)
      }
    }

    topStripe.addButtonAddedRemovedListener { updateVisibleButtons() }
    bottomStripe.addButtonAddedRemovedListener { updateVisibleButtons() }
    footer?.addButtonAddedRemovedListener { updateVisibleButtons() }
    moreButton.addComponentListener(object : ComponentAdapter() {
      override fun componentShown(e: ComponentEvent?) {
        updateVisibleButtons()
      }

      override fun componentHidden(e: ComponentEvent?) {
        updateVisibleButtons()
      }
    })
    updateVisibleButtons()
  }

  protected fun updateVisibleButtons() {
    val hasVisibleButtons = hasButtons() || moreButton.isVisible
    if (this.hasVisibleButtons != hasVisibleButtons) {
      this.hasVisibleButtons = hasVisibleButtons
      visibleButtonsListeners.forEach { it() }
    }
  }

  internal fun addVisibleButtonsListener(listener: () -> Unit) {
    this.visibleButtonsListeners.add(listener)
  }

  fun initMoreButton(project: Project) {
    if (isPrimary) {
      if (ToolWindowStripeExtension.exists) {
          topStripe.moreButton = moreButton
      }
      else {
          topStripe.parent?.add(moreButton, BorderLayout.CENTER)
      }
      moreButton.updateState(project)
    }
  }

  fun updateResizeState(toolbar: ToolWindowToolbar?) {
    myResizeManager.updateState(toolbar)
  }

  fun updateNamedState() {
    if (isVisible && ResizeStripeManager.isShowNames()) {
      myResizeManager.updateNamedState()
    }
  }

  open fun createBorder():Border = JBUI.Borders.empty()
  open fun getBorderColor(): Color = JBUI.CurrentTheme.ToolWindow.borderColor()

  override fun getComponentGraphics(graphics: Graphics?): Graphics? {
    return InternalUICustomization.runGlobalCGTransformWithInactiveFrameSupport(this, graphics as Graphics2D)
  }

  internal abstract fun getStripeFor(anchor: ToolWindowAnchor): AbstractDroppableStripe

  internal fun getButtonFor(toolWindowId: String): StripeButtonManager? {
    return topStripe.getButtons().find { it.id == toolWindowId }
           ?: bottomStripe.getButtons().find { it.id == toolWindowId }
           ?: footerStripe?.getButtons()?.find { it.id == toolWindowId }
  }

  internal open fun getStripeFor(screenPoint: Point): StripeV2? {
    if (rootPane?.isShowing != true) {
      return null
    }
    if (topStripe.containsPoint(screenPoint)) {
      return topStripe
    }
    if (!ToolWindowStripeExtension.exists && bottomStripe.containsPoint(screenPoint)) {
      return bottomStripe
    }
    return null
  }

  fun hasButtons(): Boolean {
    return topStripe.getButtons().isNotEmpty() ||
           bottomStripe.getButtons().isNotEmpty() ||
           footerStripe?.getButtons()?.isNotEmpty() == true
  }

  fun hasVisibleButtons(): Boolean = hasVisibleButtons

  internal fun focusFirstItem(): Boolean {
    val button = getFocusableButtons().firstOrNull() ?: return false
    IdeFocusManager.getGlobalInstance().requestFocusInProject(button, ProjectUtil.getProjectForComponent(this))
    return true
  }

  private fun getFocusableButtons(): List<Component> {
    return ComponentUtil.findComponentsOfType(this, AbstractSquareStripeButton::class.java)
      .filter { it.isShowing && it.isEnabled }
      .sortedBy { if (anchor.isHorizontal) it.locationOnScreen.x else it.locationOnScreen.y }
  }

  fun reset() {
    topStripe.reset()
    bottomStripe.reset()
    footerStripe?.reset()
  }

  fun startDrag() {
    revalidate()
    repaint()
  }

  fun stopDrag(): Unit = startDrag()

  internal fun tryDroppingOnGap(data: LayoutData, gap: Int, dropRectangle: Rectangle, doLayout: () -> Unit) {
    val sideDistance = data.eachY + gap - dropRectangle.y + dropRectangle.height
    if (sideDistance > 0) {
      data.dragInsertPosition = -1
      data.dragToSide = false
      data.dragTargetChosen = true
      doLayout()
    }
  }

  companion object {
    fun updateButtons(panel: JComponent) {
      ComponentUtil.findComponentsOfType(panel, SquareStripeButton::class.java).forEach { it.update() }
      panel.revalidate()
      panel.repaint()
    }

    internal fun remove(panel: AbstractDroppableStripe, toolWindow: ToolWindow) {
      val component = panel.components.firstOrNull { it is SquareStripeButton && it.toolWindow.id == toolWindow.id } ?: return
      panel.remove(component)
      panel.revalidate()
      panel.repaint()
    }
  }

  internal open class StripeV2(protected val toolBar: ToolWindowToolbar,
    paneId: String,
    override val anchor: ToolWindowAnchor,
    override val split: Boolean = false,
                          layout : LayoutManager = VerticalFlowLayout(0, 0)
  ) : AbstractDroppableStripe(paneId, layout) {
    var bottomAnchorDropAreaComponent: JComponent? = null
    override val isNewStripes: Boolean
      get() = true

    override fun getDropToSide(): Boolean {
      if (split) {
        return true
      }
      val dropToSide = super.getDropToSide()
      if (dropToSide == null) {
        return false
      }
      return dropToSide
    }

    override fun containsPoint(screenPoint: Point): Boolean {
      if (!isOverToolbar(screenPoint)) {
        getDropArea()?.let { area ->
          return area.containsPoint(screenPoint, if (anchor.isHorizontal && !isHorizontal()) split else null)
        }
      }

      if (anchor == ToolWindowAnchor.LEFT || anchor == ToolWindowAnchor.RIGHT) {
        // With ToolWindowStripeExtension the whole column height is the drop zone
        val halfColumn = !ToolWindowStripeExtension.exists

        if (!toolBar.isShowing) {
          val bounds = Rectangle(rootPane.locationOnScreen, rootPane.size)
          if (halfColumn) bounds.height /= 2

          val toolWindowWidth = getFirstVisibleToolWindowSize(true)

          if (anchor == ToolWindowAnchor.RIGHT) {
            bounds.x = bounds.x + bounds.width - toolWindowWidth
          }

          bounds.width = toolWindowWidth

          return bounds.contains(screenPoint)
        }

        val bounds = Rectangle(toolBar.locationOnScreen, toolBar.size)
        if (halfColumn) bounds.height /= 2

        val toolWindowWidth = getFirstVisibleToolWindowSize(true)

        bounds.width += toolWindowWidth
        if (anchor == ToolWindowAnchor.RIGHT) {
          bounds.x -= toolWindowWidth
        }
        return bounds.contains(screenPoint)
      }
      if (anchor == ToolWindowAnchor.BOTTOM) {
        val rootBounds = Rectangle(rootPane.locationOnScreen, rootPane.size)
        val toolWindowHeight = max(getFirstVisibleToolWindowSize(false), height + JBUI.scale(40))
        val bounds = Rectangle(rootBounds.x, rootBounds.y + rootBounds.height - toolWindowHeight - getStatusBarHeight(),
                               rootBounds.width / 2, toolWindowHeight)
        if (split) {
          bounds.x += bounds.width
        }
        return bounds.contains(screenPoint)
      }
      return super.containsPoint(screenPoint)
    }

    internal fun getDropArea(): ToolWindowDropArea? {
      val pane = bottomAnchorDropAreaComponent as? ToolWindowPane ?: return null
      if (!pane.isShowing) {
        return null
      }
      val component = pane.getComponentAt(anchor)?.takeIf { it.isShowing && it.width > 0 && it.height > 0 }
      val isVertical = anchor.isSplitVertically
      val sideWidth = if (isVertical) getFirstVisibleToolWindowSize(true) else JBUI.scale(200) * 2
      val bounds = getToolWindowDropAreaBounds(
        anchor = anchor,
        paneBounds = Rectangle(pane.locationOnScreen, pane.size),
        documentBounds = pane.getDocumentComponent()?.takeIf { it.isShowing }?.let { Rectangle(it.locationOnScreen, it.size) },
        componentBounds = component?.let { Rectangle(it.locationOnScreen, it.size) },
        sideWidth = sideWidth,
      )
      return ToolWindowDropArea(bounds, isVertical, component as? Splitter)
    }

    internal fun isOverToolbar(screenPoint: Point): Boolean {
      return toolBar.isShowing && Rectangle(toolBar.locationOnScreen, toolBar.size).contains(screenPoint)
    }

    override fun getComponentGraphics(graphics: Graphics?): Graphics {
      return InternalUICustomization.runGlobalCGTransformWithInactiveFrameSupport(this, graphics as Graphics2D)
    }

    protected fun getFirstVisibleToolWindowSize(width: Boolean): Int {
      for (button in getButtons()) {
        if (button.toolWindow.isVisible) {
          if (width) {
            return (rootPane.width * button.windowDescriptor.weight).toInt()
          }
          return (rootPane.height * button.windowDescriptor.weight).toInt()
        }
      }

      return JBUI.scale(350)
    }

    protected fun getStatusBarHeight(): Int {
      val statusBar = WindowManager.getInstance().getStatusBar(this, null)
      if (statusBar != null) {
        val component = statusBar.component
        if (component != null && component.isVisible) {
          return component.height
        }
      }
      return 0
    }

    override fun getToolWindowDropAreaScreenBounds(): Rectangle {
      getDropArea()?.let { return it.bounds }

      val size = toolBar.size

      if (anchor == ToolWindowAnchor.LEFT) {
        val locationOnScreen = toolBar.locationOnScreen
        return Rectangle(locationOnScreen.x + size.width, locationOnScreen.y, getFirstVisibleToolWindowSize(true), size.height)
      }
      if (anchor == ToolWindowAnchor.RIGHT) {
        val locationOnScreen = toolBar.locationOnScreen
        val toolWindowSize = getFirstVisibleToolWindowSize(true)
        return Rectangle(locationOnScreen.x  - toolWindowSize, locationOnScreen.y, toolWindowSize, size.height)
      }
      if (anchor == ToolWindowAnchor.BOTTOM) {
        val pane = bottomAnchorDropAreaComponent ?: rootPane
        val rootBounds = Rectangle(pane.locationOnScreen, pane.size)
        val toolWindowHeight = getFirstVisibleToolWindowSize(false)
        return Rectangle(rootBounds.x, rootBounds.y + rootBounds.height - toolWindowHeight, rootBounds.width, toolWindowHeight)
      }
      return super.getToolWindowDropAreaScreenBounds()
    }

    override fun getButtonFor(toolWindowId: String): StripeButtonManager? = toolBar.getButtonFor(toolWindowId)

    override fun tryDroppingOnGap(data: LayoutData, gap: Int, insertOrder: Int) {
      if (useSplitGap) {
        super.tryDroppingOnGap(data, gap, insertOrder)
        return
      }
      toolBar.tryDroppingOnGap(data, gap, dropRectangle) {
        layoutDragButton(data, gap)
      }
    }

    override fun toString(): String = "StripeNewUi(anchor=$anchor)"
  }

  protected open val accessibleGroupName: @NlsSafe String get() = UIBundle.message("toolbar.group.default.accessible.group.name")

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) accessibleContext = AccessibleToolWindowToolbar()
    accessibleContext.accessibleName = accessibleGroupName

    return accessibleContext
  }

  private inner class AccessibleToolWindowToolbar : AccessibleJPanel() {
    override fun getAccessibleRole(): AccessibleRole = AccessibilityUtils.GROUPED_ELEMENTS
  }
}
