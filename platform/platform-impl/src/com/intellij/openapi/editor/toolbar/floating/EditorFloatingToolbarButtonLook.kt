// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.toolbar.floating

import com.intellij.openapi.actionSystem.ActionButtonComponent
import com.intellij.openapi.actionSystem.ex.ActionButtonLook
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.util.EditorUIUtil
import com.intellij.openapi.editor.impl.EditorToolbarButtonLook
import java.awt.Color
import java.awt.Graphics
import java.awt.Rectangle
import javax.swing.Icon
import javax.swing.JComponent

/**
 * Paints the buttons of an editor floating toolbar.
 * When the editor color scheme is opposite to the IDE theme, it paints them as [EditorToolbarButtonLook] does.
 * Otherwise, it paints them as [ActionButtonLook.SYSTEM_LOOK] does.
 */
internal class EditorFloatingToolbarButtonLook(private val editor: Editor) : ActionButtonLook() {
  private val colorsSchemeLook = EditorToolbarButtonLook(editor)

  override fun paintBackground(g: Graphics, component: JComponent, @ActionButtonComponent.ButtonState state: Int) {
    look().paintBackground(g, component, state)
  }

  override fun paintBackground(g: Graphics?, component: JComponent, color: Color?) {
    look().paintBackground(g, component, color)
  }

  override fun paintBorder(g: Graphics?, component: JComponent?, state: Int) {
    look().paintBorder(g, component, state)
  }

  override fun paintBorder(g: Graphics?, component: JComponent?, color: Color?) {
    look().paintBorder(g, component, color)
  }

  override fun paintLookBackground(g: Graphics, rect: Rectangle, color: Color) {
    look().paintLookBackground(g, rect, color)
  }

  override fun paintLookBorder(g: Graphics, rect: Rectangle, color: Color) {
    look().paintLookBorder(g, rect, color)
  }

  override fun paintIcon(g: Graphics?, actionButton: ActionButtonComponent?, icon: Icon?, x: Int, y: Int) {
    look().paintIcon(g, actionButton, icon, x, y)
  }

  override fun updateUI() {
    SYSTEM_LOOK.updateUI()
  }

  private fun look(): ActionButtonLook {
    if (EditorUIUtil.isColorsSchemeOppositeToTheme(editor)) {
      return colorsSchemeLook
    }
    return SYSTEM_LOOK
  }
}
