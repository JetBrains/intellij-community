// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.devkit.uiDsl.sandbox.items
import com.intellij.openapi.Disposable
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import javax.swing.JComponent
import javax.swing.ScrollPaneConstants

private const val ITEM_COUNT = 20
private const val LINE_COUNT = 10
private const val VISIBLE_ROWS = 4
private const val COLUMNS = 40

internal class JBScrollPanePanel : UISandboxPanel {

  override val title: String = "JBScrollPane"

  override fun createContent(disposable: Disposable): JComponent {
    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.description"))
      }

      group(DevkitUiDslBundle.message("sandbox.border.title.variants")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.default.note"))
        }
        row(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.label.vertical")) {
          cell(JBScrollPane(createList()))
            .applyToComponent {
              isOverlappingScrollBar = true
            }
        }
        row(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.label.both")) {
          cell(JBScrollPane(createTextArea()))
        }.topGap(TopGap.MEDIUM)
        row(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.label.no.horizontal")) {
          val textArea = createTextArea().apply {
            lineWrap = true
            wrapStyleWord = true
          }
          cell(JBScrollPane(textArea, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER))
        }.topGap(TopGap.MEDIUM)
      }

      group(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.group.ui.dsl")) {
        row {
          text(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.ui.dsl.note"))
        }
        row {
          scrollCell(createTextArea().apply { isEditable = false })
            .label(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.label.scroll.cell"), LabelPosition.TOP)
            .align(AlignY.FILL)
            .gap(RightGap.COLUMNS)
          list(items(ITEM_COUNT))
            .label(DevkitUiDslBundle.message("sandbox.jb.scroll.pane.label.list.cell"), LabelPosition.TOP)
            .align(AlignY.FILL)
            .applyToComponent {
              visibleRowCount = VISIBLE_ROWS
            }
        }
      }
    }
  }

  private fun createList(): JBList<String> {
    return JBList(items(ITEM_COUNT)).apply {
      visibleRowCount = VISIBLE_ROWS
      cellRenderer = textListCellRenderer { it }
    }
  }

  private fun createTextArea(): JBTextArea {
    return JBTextArea(VISIBLE_ROWS, COLUMNS).apply {
      text = (1..LINE_COUNT).joinToString("\n") { DevkitUiDslBundle.message("sandbox.jb.scroll.pane.line", it) }
      caretPosition = 0
    }
  }
}
