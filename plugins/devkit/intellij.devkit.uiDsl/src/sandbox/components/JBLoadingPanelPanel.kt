// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.LoadingDecorator
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBLoadingPanel
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBDimension
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.SwingConstants

internal class JBLoadingPanelPanel : UISandboxPanel {

  override val title: String = "JBLoadingPanel"

  override fun createContent(disposable: Disposable): JComponent {
    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.jb.loading.panel.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.states.and.variants")) {
        row(DevkitUiDslBundle.message("sandbox.jb.loading.panel.label.loaded")) {
          cell(setUp(JBLoadingPanel(BorderLayout(), disposable)))
        }
        row(DevkitUiDslBundle.message("sandbox.jb.loading.panel.label.default.text")) {
          cell(setUp(JBLoadingPanel(BorderLayout(), disposable)).apply { startLoading() })
        }.topGap(TopGap.MEDIUM)
        row(DevkitUiDslBundle.message("sandbox.jb.loading.panel.label.custom.text")) {
          cell(setUp(JBLoadingPanel(BorderLayout(), disposable)).apply {
            setLoadingText(DevkitUiDslBundle.message("sandbox.jb.loading.panel.loading.text"))
            startLoading()
          })
        }.topGap(TopGap.MEDIUM)
        row(DevkitUiDslBundle.message("sandbox.jb.loading.panel.label.no.text")) {
          cell(setUp(JBLoadingPanel(BorderLayout(), disposable)).apply {
            setLoadingText(null)
            startLoading()
          })
        }.topGap(TopGap.MEDIUM)
        row(DevkitUiDslBundle.message("sandbox.jb.loading.panel.label.overlay")) {
          val loadingPanel = JBLoadingPanel(BorderLayout()) { content ->
            LoadingDecorator(content, disposable, -1).apply { overlayBackground = LoadingDecorator.OVERLAY_BACKGROUND }
          }
          cell(setUp(loadingPanel).apply { startLoading() })
        }.topGap(TopGap.MEDIUM)
      }
    }
  }

  private fun setUp(loadingPanel: JBLoadingPanel): JBLoadingPanel {
    return loadingPanel.apply {
      // The border is on the loading panel, so that the overlay does not cover it.
      border = IdeBorderFactory.createBorder()
      // The loading panel takes its preferred size from the content panel.
      contentPanel.apply {
        add(JBLabel(DevkitUiDslBundle.message("sandbox.jb.loading.panel.content"), SwingConstants.CENTER), BorderLayout.CENTER)
        preferredSize = JBDimension(PANEL_WIDTH, PANEL_HEIGHT)
      }
    }
  }
}

private const val PANEL_WIDTH = 480
private const val PANEL_HEIGHT = 120
