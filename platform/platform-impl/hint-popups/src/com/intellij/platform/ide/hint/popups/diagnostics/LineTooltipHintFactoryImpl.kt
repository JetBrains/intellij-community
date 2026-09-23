// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.diagnostics

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.intellij.codeInsight.hint.LineTooltipHintFactory
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.hint.TooltipContent
import com.intellij.ide.TooltipEvent
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.platform.compose.swing.composeSwingPopupContent
import com.intellij.ui.AppUIUtil
import com.intellij.ui.HintHint
import com.intellij.ui.LightweightHint
import com.intellij.ui.popup.ContentFittingPanel
import com.intellij.util.ui.JBUI
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Row
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.modifier.SwingModifier
import java.awt.BorderLayout
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.SwingUtilities

internal class LineTooltipHintFactoryImpl : LineTooltipHintFactory {
  override fun createHint(
    renderer: LineTooltipRenderer,
    content: TooltipContent,
    expanded: Boolean,
    editor: Editor,
    point: Point,
    alignToRight: Boolean,
    hintHint: HintHint,
    canAutoHide: (TooltipEvent) -> Boolean,
  ): LightweightHint {
    val lifetime = Disposer.newDisposable("line tooltip")
    EditorUtil.disposeWithEditor(editor, lifetime)

    val diagnostic = HoverDiagnostic(renderer, content, expanded)
    val style = TooltipStyle(hintHint)
    val showActions = hintHint.isAwtTooltip
    val requestFocus = hintHint.isRequestFocus
    val origin = Point(point)
    var hint: LightweightHint? = null
    val content = composeSwingPopupContent(lifetime) {
      var currentExpanded by remember { mutableStateOf(expanded) }
      DiagnosticTooltip(
        diagnostic = diagnostic,
        expanded = currentExpanded,
        editor = editor,
        style = style,
        onExpandedChange = { currentExpanded = it },
        onDismiss = { hint?.hide() },
        modifier = SwingModifier.background(style.textBackground, RectangleShape),
        showActions = showActions,
        requestFocus = requestFocus,
      )
    }
    AppUIUtil.targetToDevice(content, editor.component.rootPane.layeredPane)
    val component = ContentFittingPanel(BorderLayout()).apply {
      isOpaque = false
      add(content, BorderLayout.CENTER)
    }

    val lineTooltipHint = LineTooltipHint(component, canAutoHide)
    lineTooltipHint.addHintListener { Disposer.dispose(lifetime) }
    hint = lineTooltipHint
    component.contentFitter = Runnable { lineTooltipHint.fitTo(editor, origin, alignToRight) }

    if (!hintHint.isAwtTooltip) {
      correctLocation(editor, component, point, alignToRight)
    }

    return lineTooltipHint
  }

  override fun createTooltipText(parentDisposable: Disposable, html: @NlsContexts.Tooltip String): JComponent {
    val style = infoTooltipStyle()

    return composeSwingPopupContent(parentDisposable) {
      Row(SwingModifier.background(style.textBackground, RectangleShape)) {
        TooltipHtml(
          html = html,
          style = style,
          modifier = SwingModifier
            .weight(1f)
            .padding(start = JBUI.scale(LineTooltipRenderer.CONTENT_PADDING), top = JBUI.scale(10), bottom = JBUI.scale(10)),
          contentEndPadding = 12,
        )
      }
    }
  }

  private class LineTooltipHint(
    component: JComponent,
    private val canAutoHide: (TooltipEvent) -> Boolean,
  ) : LightweightHint(component) {
    override fun canAutoHideOn(event: TooltipEvent): Boolean = canAutoHide(event) && super.canAutoHideOn(event)
  }
}

private fun LightweightHint.fitTo(editor: Editor, origin: Point, alignToRight: Boolean) {
  pack()
  if (isAwtTooltip || !isVisible) return

  val location = Point(origin)
  correctLocation(editor, component, location, alignToRight)
  updateLocation(location.x, location.y)
}

private fun correctLocation(editor: Editor, component: JComponent, point: Point, alignToRight: Boolean) {
  val layeredPane = editor.component.rootPane.layeredPane
  val size = component.preferredSize

  if (alignToRight) {
    point.x = (point.x - size.width).coerceAtLeast(0)
  }

  point.x = (point.x + 3).coerceIn(3, (layeredPane.width - size.width - 10).coerceAtLeast(3))
  point.y = (point.y + 3).coerceIn(3, (layeredPane.height - size.height - 5).coerceAtLeast(3))

  val mouse = MouseInfo.getPointerInfo()?.location ?: return
  SwingUtilities.convertPointFromScreen(mouse, layeredPane)

  val lineHeight = editor.lineHeight
  if (Rectangle(point.x, point.y - lineHeight, size.width, size.height + 2 * lineHeight).contains(mouse)) {
    val above = mouse.y - size.height - lineHeight
    point.y = if (mouse.y + size.height + lineHeight > layeredPane.height - 5 && above > 0) above else mouse.y + lineHeight
  }
}
