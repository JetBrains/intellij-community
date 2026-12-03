// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox.components

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.UISandboxPanel
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.NlsSafe
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.icons.OverlayIconOptions
import com.intellij.ui.icons.iconWithOverlay
import com.intellij.util.IconUtil
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import kotlin.math.roundToInt

private val ZOOM_LEVELS = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f, 6f, 8f)

internal class IconWithOverlayPanel : UISandboxPanel {

  override val title: String = "Icon with Overlay"

  override fun createContent(disposable: Disposable): JComponent {
    val samples = mutableListOf<Pair<JLabel, Icon>>()
    return panel {
      row {
        text(DevkitUiDslBundle.message("sandbox.icon.with.overlay.description"))
      }
      row(DevkitUiDslBundle.message("sandbox.icon.with.overlay.label.zoom")) {
        comboBox(ZOOM_LEVELS, textListCellRenderer { it?.let(::formatZoom) })
          .onChanged { comboBox ->
            val zoom = comboBox.item ?: return@onChanged
            for ((label, sample) in samples) {
              label.icon = IconUtil.scale(sample, null, zoom)
            }
          }
      }
      group(DevkitUiDslBundle.message("sandbox.border.title.overlay.icon.of.main.icon.size")) {
        overlayRow(AllIcons.Modifiers.Plus, samples)
          .rowComment(DevkitUiDslBundle.message("sandbox.icon.with.overlay.todo.small.modifiers"))
      }
    }
  }

  private fun Panel.overlayRow(overlay: Icon, samples: MutableList<Pair<JLabel, Icon>>): Row {
    val main = AllIcons.Nodes.Folder
    val icons = listOf(
      DevkitUiDslBundle.message("sandbox.icon.with.overlay.main.icon") to main,
      DevkitUiDslBundle.message("sandbox.icon.with.overlay.overlay.icon") to overlay,
      DevkitUiDslBundle.message("sandbox.icon.with.overlay.top.left") to iconWithOverlay(main, overlay, OverlayIconOptions.topLeft()),
      DevkitUiDslBundle.message("sandbox.icon.with.overlay.top.right") to iconWithOverlay(main, overlay, OverlayIconOptions.topRight()),
      DevkitUiDslBundle.message("sandbox.icon.with.overlay.bottom.left") to iconWithOverlay(main, overlay, OverlayIconOptions.bottomLeft()),
      DevkitUiDslBundle.message("sandbox.icon.with.overlay.bottom.right") to iconWithOverlay(main, overlay, OverlayIconOptions.bottomRight()),
    )
    return row {
      for ((text, icon) in icons) {
        val label = icon(icon).comment(text).component
        samples.add(label to icon)
      }
    }
  }
}

private fun formatZoom(zoom: Float): @NlsSafe String = "${(zoom * 100).roundToInt()}%"
