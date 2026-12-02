// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.HideableTitledPanel
import com.intellij.ui.TitledSeparator
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.UIUtil
import javax.swing.JComponent

internal class HideableTitledPanelPanel : UISandboxPanel {

  override val title: String = "HideableTitledPanel"

  override fun createContent(disposable: Disposable): JComponent {
    val title = DevkitUiDslBundle.message("sandbox.hideable.titled.panel.title")

    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.hideable.titled.panel.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.states")) {
        row(DevkitUiDslBundle.message("sandbox.hideable.titled.panel.label.expanded")) {
          cell(BaselineHideableTitledPanel(title, createContent(), true)).align(AlignX.FILL)
        }
        row(DevkitUiDslBundle.message("sandbox.hideable.titled.panel.label.collapsed")) {
          cell(BaselineHideableTitledPanel(title, createContent(), false)).align(AlignX.FILL)
        }.topGap(TopGap.MEDIUM)
      }

      group(DevkitUiDslBundle.message("sandbox.hideable.titled.panel.group.ui.dsl")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.hideable.titled.panel.ui.dsl.note"))
        }
        collapsibleGroup(title) {
          row {
            checkBox(DevkitUiDslBundle.message("sandbox.hideable.titled.panel.check.box"))
          }
        }.expanded = true
      }
    }
  }

  private fun createContent(): JComponent {
    return panel {
      row {
        checkBox(DevkitUiDslBundle.message("sandbox.hideable.titled.panel.check.box"))
      }
    }
  }
}

/**
 * Reports the baseline of its title, so that a Kotlin UI DSL row aligns the row label with the title.
 * [HideableTitledPanel] itself reports no baseline, and the row then centers the row label against the title and the content.
 */
@Suppress("DEPRECATION")
private class BaselineHideableTitledPanel(title: @NlsContexts.Separator String, content: JComponent, expanded: Boolean)
  : HideableTitledPanel(title, content, expanded) {

  override fun getBaseline(width: Int, height: Int): Int {
    val separator = UIUtil.findComponentOfType(this, TitledSeparator::class.java) ?: return -1
    val label = separator.label
    val labelSize = label.preferredSize
    val labelBaseline = label.getBaseline(labelSize.width, labelSize.height)
    if (labelBaseline < 0) return -1

    // The separator centers the label vertically, and its parents put it at their top.
    val separatorInsets = separator.insets
    val separatorContentHeight = separator.preferredSize.height - separatorInsets.top - separatorInsets.bottom
    var result = separatorInsets.top + maxOf(0, (separatorContentHeight - labelSize.height) / 2) + labelBaseline
    var parent = separator.parent
    while (parent != null) {
      result += parent.insets.top
      if (parent === this) break
      parent = parent.parent
    }
    return result
  }
}
