// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.openapi.Disposable
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.JBCardLayout
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBSlidingPanel
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBDimension
import java.awt.BorderLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants

private const val STEP_COUNT = 3
private const val PANEL_WIDTH = 480
private const val PANEL_HEIGHT = 160

internal class JBSlidingPanelPanel : UISandboxPanel {

  override val title: String = "JBSlidingPanel"

  override fun createContent(disposable: Disposable): JComponent {
    val slidingPanel = JBSlidingPanel().apply {
      border = IdeBorderFactory.createBorder()
      preferredSize = JBDimension(PANEL_WIDTH, PANEL_HEIGHT)
    }
    for (step in 1..STEP_COUNT) {
      val label = JBLabel(DevkitUiDslBundle.message("sandbox.jb.sliding.panel.step", step, STEP_COUNT), SwingConstants.CENTER)
      slidingPanel.add(stepId(step), JPanel(BorderLayout()).apply { add(label, BorderLayout.CENTER) })
    }

    var current = 1
    val back = JButton(DevkitUiDslBundle.message("sandbox.jb.sliding.panel.back"))
    val next = JButton(DevkitUiDslBundle.message("sandbox.jb.sliding.panel.next"))
    fun update() {
      back.isEnabled = current > 1
      next.isEnabled = current < STEP_COUNT
    }
    back.addActionListener {
      current--
      slidingPanel.swipe(stepId(current), JBCardLayout.SwipeDirection.BACKWARD)
      update()
    }
    next.addActionListener {
      current++
      slidingPanel.swipe(stepId(current), JBCardLayout.SwipeDirection.FORWARD)
      update()
    }
    update()

    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.jb.sliding.panel.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.jb.sliding.panel.group.steps")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.jb.sliding.panel.default.note"))
        }
        row {
          cell(slidingPanel)
        }
        row {
          cell(back)
          cell(next)
        }
      }
    }
  }

  private fun stepId(step: Int): String = step.toString()
}
