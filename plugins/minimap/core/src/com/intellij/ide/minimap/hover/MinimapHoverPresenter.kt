// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.minimap.hover

import com.intellij.ide.minimap.MinimapPanel
import com.intellij.ide.minimap.MinimapUsageCollector
import com.intellij.ide.minimap.geometry.MinimapLineGeometryUtil
import com.intellij.ide.minimap.render.MinimapRenderContext
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.ui.JBColor
import com.intellij.util.animation.Animation
import com.intellij.util.animation.DoubleRectangleFunction
import com.intellij.util.animation.Easing
import com.intellij.util.animation.JBAnimator
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import kotlin.math.roundToInt

class MinimapHoverPresenter(private val panel: MinimapPanel) {
  private val hoverPainter = MinimapHoverPainter()
  private val balloonController = MinimapBalloonController(panel)
  private val frameAnimator = JBAnimator(panel).setName("MinimapHoverFrame")
  private var activeTarget: MinimapHoverTarget? = null
  private var balloonTarget: MinimapHoverTarget? = null // the target whose text the balloon shows
  private var frameRect: Rectangle? = null
  private var frameDeclarationWidth = 0
  private var frameAnimationId = 0L
  private var lastContext: MinimapRenderContext? = null

  fun setContext(context: MinimapRenderContext?) {
    lastContext = context
  }

  /**
   * Moves the frame and the balloon to [target].
   * A switch to another entry glides, and the balloon text changes when the glide ends.
   * The first target and a new target of the same entry take effect at once.
   * A null [target] hides the frame and the balloon at once.
   */
  fun setTarget(target: MinimapHoverTarget?) {
    if (target == null && activeTarget == null) return
    if (target != null && target.sameAs(activeTarget)) return
    val previous = activeTarget
    activeTarget = target
    if (target == null) {
      clear()
      return
    }
    if (previous == null || previous.entry.isSameEntry(target.entry)) {
      showNow(target)
    } else {
      glideTo(target)
    }
  }

  fun paint(graphics: Graphics2D) {
    val frame = frameRect ?: return
    val context = lastContext ?: return

    val lineHeight = computeLineHeight(context)
    val leftInset = hoverFrameLeftInset()
    if (leftInset == 0) {
      hoverPainter.paint(graphics, frame, frameDeclarationWidth, lineHeight, hoverColor())
    }
    else {
      val rect = Rectangle(frame)
      rect.x += leftInset
      rect.width = (rect.width - leftInset).coerceAtLeast(1)
      val declarationWidth = (frameDeclarationWidth - leftInset).coerceAtLeast(1)
      hoverPainter.paint(graphics, rect, declarationWidth, lineHeight, hoverColor())
    }
  }

  fun hide() {
    activeTarget = null
    clear()
  }

  private fun showNow(target: MinimapHoverTarget) {
    stopFrameAnimation()
    frameRect = Rectangle(target.rect)
    frameDeclarationWidth = target.declarationWidth
    showBalloon(target)
  }

  private fun glideTo(target: MinimapHoverTarget) {
    val animationId = ++frameAnimationId
    val rectAt = DoubleRectangleFunction(Rectangle(frameRect ?: target.rect), Rectangle(target.rect))
    val fromDeclarationWidth = frameDeclarationWidth
    val animation = Animation { progress ->
      if (animationId == frameAnimationId) {
        moveFrame(rectAt.apply(progress), interpolate(fromDeclarationWidth, target.declarationWidth, progress))
      }
    }
    animation.setDuration(GLIDE_DURATION_MS)
    animation.setEasing(Easing.EASE_OUT)
    animation.runWhenExpired {
      if (animationId == frameAnimationId) {
        showBalloon(target)
      }
    }
    frameAnimator.animate(animation)
  }

  private fun moveFrame(rect: Rectangle, declarationWidth: Int) {
    val previous = frameRect
    frameRect = rect
    frameDeclarationWidth = declarationWidth
    val shown = balloonTarget
    if (shown != null) {
      balloonController.show(shown.text, rect, shown.icon)
    }
    val dirty = if (previous == null) rect else previous.union(rect)
    panel.repaint(0, dirty.y, panel.width, dirty.height)
  }

  private fun showBalloon(target: MinimapHoverTarget) {
    if (balloonTarget?.entry?.isSameEntry(target.entry) != true) {
      MinimapUsageCollector.logHoverShown(
        scaleMode = panel.settings.state.scaleMode,
      )
    }
    balloonTarget = target
    balloonController.show(target.text, target.rect, target.icon)
  }

  private fun clear() {
    stopFrameAnimation()
    frameRect = null
    balloonTarget = null
    balloonController.hide()
  }

  private fun stopFrameAnimation() {
    frameAnimationId++
    frameAnimator.stop()
  }

  private fun interpolate(from: Int, to: Int, progress: Double): Int {
    return from + ((to - from) * progress).roundToInt()
  }

  private fun computeLineHeight(context: MinimapRenderContext): Int {
    val lineCount = panel.editor.document.lineCount
    if (lineCount <= 0) return 1
    val baseLineHeight = MinimapLineGeometryUtil.baseLineHeight(lineCount, context.geometry.minimapHeight)
    val lineGap = MinimapLineGeometryUtil.lineGap(baseLineHeight)

    return MinimapLineGeometryUtil.lineHeight(baseLineHeight, lineGap).roundToInt().coerceAtLeast(1)
  }

  private fun hoverColor(): Color {
    val scheme = panel.editor.colorsScheme
    return scheme.getAttributes(EditorColors.REFERENCE_HYPERLINK_COLOR)?.foregroundColor
           ?: JBColor.BLUE
  }

  private fun hoverFrameLeftInset(): Int {
    return if (panel.settings.state.rightAligned) JBUI.scale(1) else 0
  }

  private companion object {
    private const val GLIDE_DURATION_MS = 100
  }
}
