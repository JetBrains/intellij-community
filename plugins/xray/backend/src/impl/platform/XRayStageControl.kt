// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.backend.impl.platform

import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBSlider
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.xray.shared.api.InlayHintStage
import com.intellij.xray.shared.api.XRayBundle
import com.intellij.xray.shared.api.stageName
import org.jetbrains.annotations.Nls
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.util.Hashtable
import javax.swing.JPanel

private fun stageVisibilitySettingsSummary(stage: InlayHintStage): @Nls String = when (stage) {
  InlayHintStage.ALWAYS -> XRayBundle.message("xray.inlay.stage.settings.summary.always")
  InlayHintStage.ESSENTIAL -> XRayBundle.message("xray.inlay.stage.settings.summary.essential")
  InlayHintStage.ADDITIONAL -> XRayBundle.message("xray.inlay.stage.settings.summary.additional")
  InlayHintStage.DISABLED -> XRayBundle.message("xray.inlay.stage.settings.summary.disabled")
}

internal class XRayStageControl(
  initial: InlayHintStage,
  private val onStageSelected: (InlayHintStage) -> Unit,
) : JPanel(GridBagLayout()) {
  private val slider: JBSlider
  private val commentLabel: JBLabel
  private var isSyncing = false

  init {
    val orderedStages = InlayHintStage.entries.reversed()
    val maxValue = orderedStages.size - 1

    commentLabel = JBLabel()
    commentLabel.componentStyle = UIUtil.ComponentStyle.SMALL
    commentLabel.foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
    commentLabel.text = stageVisibilitySettingsSummary(initial)
    commentLabel.isAllowAutoWrapping = true

    slider = JBSlider(0, maxValue)
    slider.snapToTicks = true
    slider.minorTickSpacing = 1
    slider.majorTickSpacing = 1
    slider.paintTicks = true
    slider.paintLabels = true

    val labelTable = Hashtable<Int, JBLabel>()
    for ((index, value) in orderedStages.withIndex()) {
      labelTable[index] = JBLabel(stageName(value))
    }

    slider.labelTable = labelTable as Hashtable<*, *>
    slider.updateUI()
    // Reserve vertical room for the tick labels by sizing the slider after the label table has been applied.
    val labelsWidth = labelTable.values.sumOf { it.preferredSize.width } + JBUI.scale(20) * (labelTable.size - 1)
    slider.preferredSize = Dimension(maxOf(JBUI.scale(300), labelsWidth), slider.preferredSize.height)
    slider.minimumSize = Dimension(labelsWidth, slider.preferredSize.height)
    slider.value = initial.visibilityRank

    slider.addChangeListener {
      if (slider.valueIsAdjusting || isSyncing) return@addChangeListener

      val selected = orderedStages[slider.value]
      commentLabel.text = stageVisibilitySettingsSummary(selected)
      onStageSelected(selected)
    }

    val c = GridBagConstraints()
    c.gridx = 0
    c.gridy = 0
    c.anchor = GridBagConstraints.WEST
    c.weightx = 1.0
    val visibilityLabel = JBLabel(XRayBundle.message("xray.inlay.stage.label"))
    add(visibilityLabel, c)

    c.gridy = 1
    c.insets = JBUI.insetsTop(6)
    add(slider, c)

    c.gridy = 2
    c.insets = JBUI.insets(10, 5, 0, 0)
    c.fill = GridBagConstraints.HORIZONTAL
    add(commentLabel, c)
  }

  fun sync(stage: InlayHintStage) {
    isSyncing = true
    try {
      slider.value = stage.visibilityRank
      commentLabel.text = stageVisibilitySettingsSummary(stage)
    }
    finally {
      isSyncing = false
    }
  }
}
