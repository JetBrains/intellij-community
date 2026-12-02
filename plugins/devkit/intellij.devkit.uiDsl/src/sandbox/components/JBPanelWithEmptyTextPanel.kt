// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.openapi.Disposable
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBDimension
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.SwingConstants

private const val PANEL_WIDTH = 400
private const val PANEL_HEIGHT = 80

internal class JBPanelWithEmptyTextPanel : UISandboxPanel {

  override val title: String = "JBPanelWithEmptyText"

  override fun createContent(disposable: Disposable): JComponent {
    val emptyText = DevkitUiDslBundle.message("sandbox.jb.panel.with.empty.text.empty")

    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.jb.panel.with.empty.text.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.states.and.variants")) {
        row(DevkitUiDslBundle.message("sandbox.jb.panel.with.empty.text.label.empty")) {
          cell(createPanel().withEmptyText(emptyText))
        }
        row(DevkitUiDslBundle.message("sandbox.jb.panel.with.empty.text.label.action")) {
          val panel = createPanel().withEmptyText(emptyText)
          panel.emptyText.appendSecondaryText(DevkitUiDslBundle.message("sandbox.jb.panel.with.empty.text.action"),
                                              SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
            panel.add(createContentLabel(), BorderLayout.CENTER)
            panel.revalidate()
            panel.repaint()
          }
          cell(panel)
        }.topGap(TopGap.MEDIUM)
        row(DevkitUiDslBundle.message("sandbox.jb.panel.with.empty.text.label.content")) {
          cell(createPanel().withEmptyText(emptyText).apply { add(createContentLabel(), BorderLayout.CENTER) })
        }.topGap(TopGap.MEDIUM)
      }
    }
  }

  private fun createPanel(): JBPanelWithEmptyText {
    return JBPanelWithEmptyText(BorderLayout()).apply {
      border = IdeBorderFactory.createBorder()
      preferredSize = JBDimension(PANEL_WIDTH, PANEL_HEIGHT)
    }
  }

  private fun createContentLabel(): JComponent {
    return JBLabel(DevkitUiDslBundle.message("sandbox.jb.panel.with.empty.text.content"), SwingConstants.CENTER)
  }
}
