// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.toolbar.floating

import com.intellij.codeInsight.daemon.impl.HintRenderer.Companion.BACKGROUND_ALPHA
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.actionSystem.toolbarLayout.ToolbarLayoutStrategy
import com.intellij.ui.ClientProperty
import com.intellij.ui.JBColor
import com.intellij.ui.paint.useCopy
import org.jetbrains.annotations.ApiStatus
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.RenderingHints
import javax.swing.JComponent

@Suppress("UseJBColor") // an editor picks the variant by its color scheme
internal val LIGHT_BACKGROUND = Color(0xEDEDED)

@Suppress("UseJBColor") // an editor picks the variant by its color scheme
internal val DARK_BACKGROUND = Color(0x454A4D)

private val BACKGROUND = JBColor.namedColor("Toolbar.Floating.background", JBColor(LIGHT_BACKGROUND, DARK_BACKGROUND))

@ApiStatus.NonExtendable
abstract class AbstractFloatingToolbarComponent(
  actionGroup: ActionGroup,
  ownerComponent: JComponent,
  parentDisposable: Disposable,
) : ActionToolbarImpl(ActionPlaces.CONTEXT_TOOLBAR, actionGroup, true),
    FloatingToolbarComponent {

  private val transparentComponent = ToolbarTransparentComponent()
  private val componentAnimator = TransparentComponentAnimator(transparentComponent, parentDisposable)

  override var backgroundAlpha: Float = BACKGROUND_ALPHA

  override var showingTime: Int by componentAnimator::showingTime

  override var hidingTime: Int by componentAnimator::hidingTime

  override var retentionTime: Int by componentAnimator::retentionTime

  override var autoHideable: Boolean by componentAnimator::autoHideable

  protected open fun isComponentOnHold(): Boolean = false

  /**
   * Returns the color of the toolbar background.
   */
  @ApiStatus.Internal
  protected open fun backgroundColor(): Color = BACKGROUND

  init {
    targetComponent = ownerComponent
    minimumButtonSize = Dimension(22, 22)
    setSkipWindowAdjustments(true)
    isReservePlaceAutoPopupIcon = false
    isOpaque = false
    layoutStrategy = ToolbarLayoutStrategy.NOWRAP_STRATEGY
  }

  override fun addNotify() {
    super.addNotify()
    updateActionsImmediately(true)
  }

  override fun actionsUpdated(forced: Boolean, newVisibleActions: List<AnAction>) {
    super.actionsUpdated(forced, newVisibleActions)
    transparentComponent.fireActionsUpdated()
  }

  override fun scheduleShow(): Unit = componentAnimator.scheduleShow()

  override fun scheduleHide(): Unit = componentAnimator.scheduleHide()

  override fun hideImmediately(): Unit = componentAnimator.hideImmediately()

  override fun paintComponent(g: Graphics) {
    g.useCopy { graphics ->
      val opacity = transparentComponent.getOpacity() * backgroundAlpha
      graphics.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, opacity)
      graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      graphics.color = backgroundColor()
      graphics.fillRoundRect(0, 0, bounds.width, bounds.height, 6, 6)

      super.paintComponent(graphics)
    }
  }

  override fun paintChildren(g: Graphics) {
    g.useCopy { graphics ->
      val opacity = transparentComponent.getOpacity()
      graphics.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, opacity)
      super.paintChildren(graphics)
    }
  }

  private inner class ToolbarTransparentComponent : TransparentComponent {
    private val toolbar = this@AbstractFloatingToolbarComponent

    private var isVisible = false
    private var opacity: Float = 0.0f

    init {
      ClientProperty.put(toolbar, ActionToolbarImpl.SUPPRESS_FAST_TRACK, true)
    }

    fun getOpacity(): Float = opacity

    override fun setOpacity(opacity: Float) {
      this.opacity = opacity
    }

    override fun isComponentOnHold(): Boolean = toolbar.isComponentOnHold()

    override fun showComponent() {
      isVisible = true
      toolbar.updateActionsImmediately(true)
    }

    override fun hideComponent() {
      if (!isVisible) return
      isVisible = false
      toolbar.updateActionsImmediately(false)
    }

    override fun repaintComponent() = toolbar.component.repaint()

    fun fireActionsUpdated() {
      toolbar.isVisible = isVisible && toolbar.hasVisibleActions()
    }
  }
}