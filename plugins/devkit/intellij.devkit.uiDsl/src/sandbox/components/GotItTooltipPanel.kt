// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.devkit.uiDsl.sandbox.actionLinkRow
import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.util.Disposer
import com.intellij.ui.GotItTooltip
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.panel
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.PropertyKey
import java.net.URI
import javax.swing.JButton
import javax.swing.JComponent

private const val DOCS_URL: @NonNls String = "https://plugins.jetbrains.com/docs/intellij/got-it-tooltip.html"
private const val ID_PREFIX: @NonNls String = "sandbox.got.it.tooltip."
private const val DEMO_ACTION_ID: @NonNls String = "ShowGotItDemo"

internal class GotItTooltipPanel : UISandboxPanel {

  override val title: String = "GotItTooltip"

  private var shownTooltip: GotItTooltip? = null

  override fun createContent(disposable: Disposable): JComponent {
    val text = DevkitUiDslBundle.message("sandbox.got.it.tooltip.tooltip.text")
    val header = DevkitUiDslBundle.message("sandbox.got.it.tooltip.tooltip.header")

    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.got.it.tooltip.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.variants")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.got.it.tooltip.default.note"))
        }
        sample("text", "sandbox.got.it.tooltip.label.text") {
          GotItTooltip(it, text, disposable)
        }
        sample("header", "sandbox.got.it.tooltip.label.header") {
          GotItTooltip(it, text, disposable).withHeader(header)
        }
        sample("link", "sandbox.got.it.tooltip.label.link") {
          GotItTooltip(it, text, disposable)
            .withHeader(header)
            .withBrowserLink(DevkitUiDslBundle.message("sandbox.got.it.tooltip.tooltip.link"), URI(DOCS_URL).toURL())
        }
        sample("secondary", "sandbox.got.it.tooltip.label.secondary") {
          GotItTooltip(it, text, disposable)
            .withHeader(header)
            .withSecondaryButton(DevkitUiDslBundle.message("sandbox.got.it.tooltip.tooltip.secondary"))
        }
        sample("timeout", "sandbox.got.it.tooltip.label.timeout") {
          GotItTooltip(it, text, disposable).withHeader(header).withTimeout()
        }
      }

      actionLinkRow(DevkitUiDslBundle.message("sandbox.got.it.tooltip.demo"), DEMO_ACTION_ID)
    }
  }

  private fun Panel.sample(id: @NonNls String,
                           @PropertyKey(resourceBundle = "messages.DevkitUiDslBundle") labelKey: String,
                           create: (String) -> GotItTooltip) {
    row(DevkitUiDslBundle.message(labelKey)) {
      val button = JButton(DevkitUiDslBundle.message("sandbox.got.it.tooltip.button"))
      button.addActionListener {
        shownTooltip?.let { Disposer.dispose(it) }
        val tooltip = create(ID_PREFIX + id).withPosition(Balloon.Position.above)
        // The IDE shows a Got It tooltip only once. The page shows the sample again on each click.
        tooltip.showCondition = { true }
        shownTooltip = tooltip
        tooltip.show(button, GotItTooltip.TOP_MIDDLE)
      }
      cell(button)
    }
  }
}
