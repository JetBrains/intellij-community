// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.JBSplitter
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBDimension
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants

private const val SPLITTER_WIDTH = 400
private const val SPLITTER_HEIGHT = 120
private const val PROPORTION = 0.4f

internal class JBSplitterPanel : UISandboxPanel {

  override val title: String = "JBSplitter"

  override fun createContent(disposable: Disposable): JComponent {
    val first = DevkitUiDslBundle.message("sandbox.jb.splitter.pane.first")
    val second = DevkitUiDslBundle.message("sandbox.jb.splitter.pane.second")

    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.jb.splitter.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.variants")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.jb.splitter.default.note"))
        }
        row(DevkitUiDslBundle.message("sandbox.jb.splitter.label.horizontal")) {
          cell(setUp(JBSplitter(false, PROPORTION), first, second))
        }
        row(DevkitUiDslBundle.message("sandbox.jb.splitter.label.vertical")) {
          cell(setUp(JBSplitter(true, PROPORTION), first, second))
        }.topGap(TopGap.MEDIUM)
        row(DevkitUiDslBundle.message("sandbox.jb.splitter.label.one.pixel")) {
          cell(setUp(OnePixelSplitter(false, PROPORTION), first, second))
        }.topGap(TopGap.MEDIUM)
      }
    }
  }

  private fun setUp(splitter: JBSplitter, first: @NlsContexts.Label String, second: @NlsContexts.Label String): JBSplitter {
    return splitter.apply {
      firstComponent = createPane(first)
      secondComponent = createPane(second)
      preferredSize = JBDimension(SPLITTER_WIDTH, SPLITTER_HEIGHT)
    }
  }

  private fun createPane(text: @NlsContexts.Label String): JComponent {
    return JPanel(BorderLayout()).apply {
      add(JBLabel(text, SwingConstants.CENTER), BorderLayout.CENTER)
      border = IdeBorderFactory.createBorder()
    }
  }
}
