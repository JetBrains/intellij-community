// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.icons.AllIcons
import com.intellij.ide.HelpTooltip
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.actionButton
import com.intellij.ui.dsl.builder.panel
import org.jetbrains.annotations.NonNls
import java.net.URI
import javax.swing.JComponent

private const val DOCS_URL: @NonNls String = "https://plugins.jetbrains.com/docs/intellij/tooltip.html"
private const val SHORTCUT: @NonNls String = "control R"

internal class HelpTooltipPanel : UISandboxPanel {

  override val title: String = "HelpTooltip"

  override fun createContent(disposable: Disposable): JComponent {
    val title = DevkitUiDslBundle.message("sandbox.help.tooltip.tooltip.title")
    val description = DevkitUiDslBundle.message("sandbox.help.tooltip.tooltip.description")

    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.help.tooltip.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.variants")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.help.tooltip.default.note"))
        }
        row(DevkitUiDslBundle.message("sandbox.help.tooltip.label.title")) {
          sampleButton(HelpTooltip().setTitle(title))
        }
        row(DevkitUiDslBundle.message("sandbox.help.tooltip.label.shortcut")) {
          sampleButton(HelpTooltip().setTitle(title).setShortcut(KeyboardShortcut.fromString(SHORTCUT)))
        }
        row(DevkitUiDslBundle.message("sandbox.help.tooltip.label.description")) {
          sampleButton(HelpTooltip().setTitle(title).setDescription(description))
        }
        row(DevkitUiDslBundle.message("sandbox.help.tooltip.label.link")) {
          sampleButton(HelpTooltip()
                         .setTitle(title)
                         .setDescription(description)
                         .setBrowserLink(DevkitUiDslBundle.message("sandbox.help.tooltip.tooltip.link"), URI(DOCS_URL).toURL()))
        }
      }
    }
  }

  private fun Row.sampleButton(tooltip: HelpTooltip) {
    actionButton(RefreshAction()).applyToComponent {
      // An action button replaces a tooltip that is installed on it, but it shows the tooltip of this presentation property.
      presentation.putClientProperty(ActionButton.CUSTOM_HELP_TOOLTIP, tooltip)
    }
  }
}

private class RefreshAction : DumbAwareAction(DevkitUiDslBundle.message("sandbox.help.tooltip.tooltip.title"), null, AllIcons.Actions.Refresh) {
  override fun actionPerformed(e: AnActionEvent) {
  }
}
