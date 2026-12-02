// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.tabbedPaneHeader
import com.intellij.util.ui.JBDimension
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.SwingConstants

private const val PANE_WIDTH = 400
private const val PANE_HEIGHT = 100

internal class JBTabbedPanePanel : UISandboxPanel {

  override val title: String = "JBTabbedPane"

  override fun createContent(disposable: Disposable): JComponent {
    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.states.and.variants")) {
        row(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.label.default")) {
          cell(createPane())
        }
        row(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.label.icon")) {
          cell(createPane(listOf(AllIcons.General.Settings, AllIcons.General.Web, AllIcons.General.GearPlain)))
        }.topGap(TopGap.MEDIUM)
        row(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.label.disabled.tab")) {
          cell(createPane().apply { setEnabledAt(2, false) })
        }.topGap(TopGap.MEDIUM)
      }

      group(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.group.ui.dsl")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.ui.dsl.note"))
        }
        row {
          tabbedPaneHeader(tabNames())
        }
      }
    }
  }

  /**
   * JBTabbedPane gives the icon to the label of a tab only when it adds the tab. A later icon change does not reach the label.
   */
  private fun createPane(icons: List<Icon?> = emptyList()): JBTabbedPane {
    return JBTabbedPane().apply {
      for ((index, tab) in tabNames().withIndex()) {
        addTab(tab, icons.getOrNull(index), JBLabel(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.content", tab), SwingConstants.CENTER))
      }
      preferredSize = JBDimension(PANE_WIDTH, PANE_HEIGHT)
    }
  }

  private fun tabNames(): List<String> {
    return listOf(DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.tab.general"),
                  DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.tab.network"),
                  DevkitUiDslBundle.message("sandbox.jb.tabbed.pane.tab.advanced"))
  }
}
